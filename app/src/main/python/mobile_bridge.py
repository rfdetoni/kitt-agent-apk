"""In-process ACP transport; the upstream KITT runtime owns every turn."""
import asyncio
import json
import os
import queue
import threading
from pathlib import Path
from urllib.parse import urlsplit


class Input:
    def __init__(self):
        self.frames = queue.Queue(maxsize=64)

    def readline(self, limit):
        return self.frames.get()


class Output:
    def __init__(self, events):
        self.events = events

    def write(self, frame):
        # Never block the runtime loop on a disconnected UI.
        self.events.put_nowait(frame)

    def flush(self):
        pass


class Bridge:
    def __init__(self, root, endpoint, model, secret):
        url = urlsplit(endpoint)
        if (url.scheme != "https" or not url.hostname or url.username or
                url.password or url.query or url.fragment):
            raise ValueError("Use an HTTPS model base URL without credentials, query or fragment")
        if not model.strip() or len(model) > 512:
            raise ValueError("Invalid model")
        self.input = Input()
        self.events = queue.Queue(maxsize=2048)
        self.closed = threading.Event()
        self.thread = threading.Thread(
            target=self._run, args=(root, endpoint.rstrip("/"), model, secret),
            name="kitt-mobile", daemon=True
        )
        self.thread.start()

    def send(self, frame):
        if self.closed.is_set() or not self.thread.is_alive():
            raise RuntimeError("Agent is disconnected")
        if len(frame.encode("utf-8")) > 1024 * 1024:
            raise ValueError("Frame too large")
        self.input.frames.put_nowait(frame + "\n")

    def poll(self):
        try:
            return self.events.get_nowait()
        except queue.Empty:
            return ""

    def stop(self):
        if not self.closed.is_set():
            self.closed.set()
            # Make room for EOF even when the input queue is saturated.
            while True:
                try:
                    self.input.frames.put_nowait("")
                    break
                except queue.Full:
                    try:
                        self.input.frames.get_nowait()
                    except queue.Empty:
                        pass

    def alive(self):
        return self.thread.is_alive()

    def _run(self, root, endpoint, model, secret):
        try:
            asyncio.run(self._serve(root, endpoint, model, secret))
        except Exception as exc:
            # Exception text may contain credentials or request payloads.
            try:
                self.events.put_nowait(json.dumps({
                    "method": "mobile/error", "params": {"message": type(exc).__name__}
                }))
            except queue.Full:
                pass
        finally:
            self.closed.set()

    async def _serve(self, root, endpoint, model, secret):
        private = Path(root).resolve()
        private.mkdir(parents=True, exist_ok=True)
        os.environ["HOME"] = str(private / "home")
        Path(os.environ["HOME"]).mkdir(mode=0o700, exist_ok=True)
        workspace = private / "workspace"
        workspace.mkdir(mode=0o700, exist_ok=True)
        os.chdir(workspace)

        from kitt.interface.headless.server import ACPServer
        from kitt.core.autonomy_store import AutonomyStore
        from kitt.composition.runtime import KittRuntime
        from kitt.core.runtime_config import RuntimeConfig
        from kitt.adapters.providers.auth import ProviderAuthService
        from kitt.adapters.providers.endpoint_security import ProviderEndpointTrustStore

        provider = "mobile"
        auth = ProviderAuthService()
        ProviderEndpointTrustStore().trust(provider, endpoint)
        profile = {
            "backend": provider, "protocol": "openai-compatible",
            "base_url": endpoint, "model": model, "supports_tools": True,
            "context_window": 8192, "max_output_tokens": 1200,
        }
        if secret:
            profile["credential_ref"] = auth.login(provider, secret, method="session").credential_ref
        # App-owned private workspace; never import arbitrary repository config.
        route = {
            "profiles": {"mobile": profile},
            "routing": {task: "mobile" for task in (
                "context-gather", "summarize", "code-generation", "code-edit", "validate-diff"
            )}
        }
        (workspace / ".kitt-router.json").write_text(json.dumps(route), encoding="utf-8")
        AutonomyStore(str(workspace)).set_preset("read_only")
        config = RuntimeConfig(
            daemon_enabled=False, daemon_auto_start=False,
            scheduler_enabled=False, wake_scheduler_enabled=False,
            executable_skills_enabled=False, retained_agents_enabled=False,
            peer_agent_messages_enabled=False, provider_failover_enabled=False,
            # Executor construction requires at least one slot. Retained
            # agents remain disabled and subagent budget remains zero.
            dream_enabled=False, max_children=1, max_subagents_per_turn=0,
            max_index_files=1000, max_index_bytes=16 * 1024 * 1024,
        )
        runtime = None
        try:
            runtime = KittRuntime.build(str(workspace), config=config)
            await runtime.start()
            self.events.put_nowait(json.dumps({"method": "mobile/ready", "params": {
                "cwd": str(workspace)
            }}))
            await ACPServer(runtime).serve(self.input, Output(self.events))
        finally:
            try:
                if runtime is not None:
                    await runtime.aclose()
            finally:
                auth.logout(provider)


def connect(root, endpoint, model, secret):
    return Bridge(root, endpoint, model, secret)
