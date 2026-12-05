"""In-process ACP transport; the upstream KITT runtime owns every turn."""
import asyncio
import json
import os
import queue
import threading
from pathlib import Path
from mobile_providers import resolve_provider
from mobile_diagnostics import exception_report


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


MOBILE_PLUGINS = frozenset({"kitt-project-intel", "kitt-dependency-audit", "kitt-openapi", "kitt-test-impact", "kitt-quality-report"})


class Bridge:
    def __init__(self, root, provider, endpoint, model, secret, autonomy="supervised", plugins_json="[]"):
        if autonomy not in {"read_only", "supervised", "autonomous"}:
            raise ValueError("Invalid mobile autonomy")
        plugins = json.loads(plugins_json)
        if not isinstance(plugins, list) or len(plugins) > len(MOBILE_PLUGINS) or any(not isinstance(name, str) or name not in MOBILE_PLUGINS for name in plugins):
            raise ValueError("Invalid mobile plugin selection")
        backend, protocol, endpoint = resolve_provider(provider, endpoint, secret)
        if not model.strip() or len(model) > 512:
            raise ValueError("Invalid model")
        self.input = Input()
        self.events = queue.Queue(maxsize=2048)
        self.closed = threading.Event()
        self.phase = "preparando workspace"
        self.thread = threading.Thread(
            target=self._run, args=(root, backend, protocol, endpoint, model, secret, autonomy, frozenset(plugins)),
            name="kitt-mobile", daemon=True
        )
        self.thread.start()

    def send(self, frame):
        if self.closed.is_set() or not self.thread.is_alive():
            raise RuntimeError("Agent is disconnected")
        if len(frame.encode("utf-8")) > 1024 * 1024:
            raise ValueError("Frame too large")
        self.input.frames.put_nowait(frame + "\n")

    def poll_batch(self):
        """One bounded bridge crossing; wait without spinning when idle."""
        frames = []
        try:
            first = self.events.get(timeout=0.25)
        except queue.Empty:
            return "[]"
        frames.append(first)
        size = len(first)
        while len(frames) < 64 and size < 512 * 1024:
            try:
                frame = self.events.get_nowait()
            except queue.Empty:
                break
            frames.append(frame)
            size += len(frame)
        return json.dumps(frames, ensure_ascii=False)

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

    def _run(self, root, backend, protocol, endpoint, model, secret, autonomy, plugins):
        try:
            asyncio.run(self._serve(root, backend, protocol, endpoint, model, secret, autonomy, plugins))
        except Exception as exc:
            # Preserve the traceback without locals or known credentials.
            try:
                self.events.put_nowait(json.dumps({
                    "method": "mobile/error", "params": {"message": type(exc).__name__, "phase": self.phase,
                                                       "details": exception_report(exc, secret)}
                }))
            except queue.Full:
                pass
        finally:
            self.closed.set()

    async def _serve(self, root, backend, protocol, endpoint, model, secret, autonomy, plugins):
        private = Path(root).resolve()
        private.mkdir(parents=True, exist_ok=True)
        os.environ["HOME"] = str(private / "home")
        Path(os.environ["HOME"]).mkdir(mode=0o700, exist_ok=True)
        workspace = private / "workspace"
        workspace.mkdir(mode=0o700, exist_ok=True)
        os.chdir(workspace)

        self.phase = "importando runtime"
        # CPython on Android may have no usable system CA file. Prefer the
        # packaged certifi trust bundle when present, never disable verification.
        try:
            import certifi
        except ImportError:
            pass
        else:
            os.environ.setdefault("SSL_CERT_FILE", certifi.where())
        from kitt.acp.server import ACPServer
        from kitt.core.autonomy_store import AutonomyStore
        from kitt.core.runtime import KittRuntime
        from kitt.core.runtime_config import RuntimeConfig
        from kitt.llm.auth import ProviderAuthService
        from kitt.llm.endpoint_security import ProviderEndpointTrustStore

        self.phase = "configurando provedor"
        provider = backend
        auth = ProviderAuthService()
        ProviderEndpointTrustStore().trust(provider, endpoint)
        profile = {
            "backend": provider, "protocol": protocol,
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
        self.phase = "configurando segurança e histórico"
        AutonomyStore(str(workspace)).set_preset(autonomy)
        config = RuntimeConfig(
            workspace_file_tools_only=True, economy_mode=True, architect_enabled=False, mcp_eager_connect=False,
            max_context_retrieval_tokens=1536,
            daemon_enabled=False, daemon_auto_start=False,
            scheduler_enabled=False, wake_scheduler_enabled=False,
            executable_skills_enabled=False, retained_agents_enabled=False,
            peer_agent_messages_enabled=False, provider_failover_enabled=False,
            dream_enabled=False, max_children=0, max_subagents_per_turn=0,
            max_index_files=1000, max_index_bytes=16 * 1024 * 1024,
        )
        runtime = None
        try:
            self.phase = "construindo runtime"
            runtime = KittRuntime.build(str(workspace), config=config)
            # Mobile plugin choices are operator preferences, never workspace metadata.
            registry = runtime.extensions.plugins
            for name, manifest in registry.discover().items():
                allowed = (name in plugins and name in MOBILE_PLUGINS and manifest.source == "builtin"
                           and manifest.permissions <= {"tools.register", "filesystem.read"})
                (registry.enable if allowed else registry.disable)(name)
            self.phase = "iniciando runtime"
            await runtime.start()
            self.phase = "sessão ACP"
            from kitt.security.workspace_file_surface import OPERATIONS
            tool_help = {
                "repo.list": ("Listar arquivos", "Liste os arquivos do workspace: "),
                "repo.read": ("Ler arquivo", "Leia o arquivo do workspace: "),
                "repo.write_file": ("Gravar arquivo com aprovação", "Crie ou edite no workspace o arquivo: "),
                "repo.graph": ("Consultar dependências com o agente", "Use repo.graph para analisar: "),
                "repo.batch_read": ("Ler vários arquivos", "Leia em lote os seguintes arquivos: "),
                "vfs.catalog": ("Explorar catálogo local", "/catalog "),
            }
            options = [{"command": "/tool:" + operation,
                        "description": tool_help[operation][0],
                        "insertion": tool_help[operation][1]} for operation in OPERATIONS]
            options.insert(0, {"command": "/graph", "description": "Grafo local sem tokens", "insertion": "/graph "})
            options.insert(0, {"command": "/catalog", "description": "Explorar ferramentas e skills sem tokens", "insertion": "/catalog "})
            for skill in runtime.skills.list_skills()[:100]:
                if skill.trusted:
                    options.append({"command": "/skill:" + skill.name,
                                    "description": skill.description[:160],
                                    "insertion": "/skill:" + skill.name + " "})
            self.events.put_nowait(json.dumps({"method": "mobile/ready", "params": {
                "cwd": str(workspace), "slashOptions": options,
                "plugins": [{"name": manifest.name, "description": manifest.description[:240],
                             "active": registry.get(manifest.name) is not None}
                            for manifest in registry.list_manifests()[:100]]
            }}))
            await ACPServer(runtime).serve(self.input, Output(self.events))
        finally:
            try:
                if runtime is not None:
                    await runtime.aclose()
            finally:
                auth.logout(provider)


def connect(root, provider, endpoint, model, secret, autonomy="supervised", plugins_json="[]"):
    return Bridge(root, provider, endpoint, model, secret, autonomy, plugins_json)
