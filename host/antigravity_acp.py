"""Authenticated ACP relay for the official Antigravity CLI (stdlib only)."""
import argparse
import hmac
import json
import os
import queue
import secrets
import shutil
import ssl
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_FRAME = 256 * 1024
LEASE = 120
METHODS = {"initialize", "session/new", "session/prompt", "session/cancel"}


class Agent:
    def __init__(self, command, cwd):
        self.cwd = str(cwd)
        self.id = secrets.token_hex(24)
        self.last = time.monotonic()
        self.closed = threading.Event()
        self.frames = queue.Queue(maxsize=64)
        self.write_lock = threading.Lock()
        self.close_lock = threading.Lock()
        self.state_lock = threading.Lock()
        self.initialize_id = None
        self.initialized = False
        self.new_id = None
        self.session_id = None
        env = os.environ.copy()
        env.pop("KITT_ACP_TOKEN", None)
        self.proc = subprocess.Popen(command, cwd=cwd, stdin=subprocess.PIPE,
                                     stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                     env=env, start_new_session=(os.name == "posix"))
        threading.Thread(target=self.read, daemon=True).start()

    def write(self, frame):
        data = json.dumps(frame, ensure_ascii=False).encode("utf-8") + b"\n"
        if len(data) > MAX_FRAME:
            raise ValueError("frame too large")
        with self.write_lock:
            if self.closed.is_set() or self.proc.poll() is not None:
                raise BrokenPipeError("agent closed")
            self.proc.stdin.write(data)
            self.proc.stdin.flush()

    def read(self):
        try:
            while not self.closed.is_set():
                line = self.proc.stdout.readline(MAX_FRAME + 1)
                if not line:
                    break
                if len(line) > MAX_FRAME:
                    raise ValueError("frame too large")
                frame = json.loads(line)
                if not isinstance(frame, dict) or frame.get("jsonrpc") != "2.0":
                    raise ValueError("invalid ACP frame")
                # No authority over the phone's filesystem, terminals, or
                # permission grants. Host-side preapproved rules still apply.
                if "method" in frame and "id" in frame:
                    if frame["method"] == "session/request_permission":
                        self.write({"jsonrpc": "2.0", "id": frame["id"],
                                    "result": {"outcome": {"outcome": "cancelled"}}})
                        frame = {"method": "mobile/permission_denied", "params": {}}
                    else:
                        self.write({"jsonrpc": "2.0", "id": frame["id"],
                                    "error": {"code": -32601, "message": "Client capability unavailable"}})
                        continue
                with self.state_lock:
                    if "method" not in frame and "id" in frame:
                        if self.initialize_id is not None and frame["id"] == self.initialize_id:
                            result = frame.get("result")
                            self.initialized = isinstance(result, dict) and result.get("protocolVersion") == 1
                            self.initialize_id = None
                        elif self.new_id is not None and frame["id"] == self.new_id:
                            result = frame.get("result")
                            sid = result.get("sessionId") if isinstance(result, dict) else None
                            if isinstance(sid, str) and 0 < len(sid) <= 512:
                                self.session_id = sid
                            self.new_id = None
                self.frames.put(frame, timeout=5)
        except (OSError, ValueError, queue.Full):
            pass
        finally:
            self.close()

    def submit(self, frame):
        if not isinstance(frame, dict) or frame.get("jsonrpc") != "2.0":
            raise ValueError("invalid ACP frame")
        method = frame.get("method")
        if method not in METHODS:
            raise ValueError("unsupported client method")
        params = frame.get("params")
        if not isinstance(params, dict):
            raise ValueError("invalid params")
        request_id = frame.get("id")
        if method != "session/cancel" and type(request_id) is not int:
            raise ValueError("integer request id required")
        if method == "session/cancel" and "id" in frame:
            raise ValueError("cancellation must be a notification")
        with self.state_lock:
            if method == "initialize":
                if self.initialized or self.initialize_id is not None:
                    raise ValueError("already initialized")
                self.initialize_id = request_id
            elif method == "session/new":
                if not self.initialized or self.new_id is not None or self.session_id is not None:
                    raise ValueError("invalid session lifecycle")
                self.new_id = request_id
            elif not self.session_id or params.get("sessionId") != self.session_id:
                raise ValueError("session does not belong to connection")
        if method == "initialize":
            params = {"protocolVersion": 1, "clientCapabilities": {}}
        elif method == "session/new":
            params = {"cwd": self.cwd, "mcpServers": []}
        elif method == "session/prompt":
            blocks = params.get("prompt")
            if not isinstance(blocks, list) or not blocks or len(blocks) > 16:
                raise ValueError("invalid prompt")
            if any(not isinstance(b, dict) or b.get("type") != "text" or
                   not isinstance(b.get("text"), str) for b in blocks):
                raise ValueError("only text prompt blocks supported")
            params = {"sessionId": params.get("sessionId"),
                      "prompt": [{"type": "text", "text": b["text"]} for b in blocks]}
        else:
            params = {"sessionId": params.get("sessionId")}
        frame = {"jsonrpc": "2.0", "method": method, "params": params,
                 **({"id": frame["id"]} if "id" in frame else {})}
        self.write(frame)

    def poll(self):
        items = []
        try:
            items.append(self.frames.get(timeout=0.5))
        except queue.Empty:
            pass
        while len(items) < 8:
            try:
                items.append(self.frames.get_nowait())
            except queue.Empty:
                break
        return {"frames": items, "alive": not self.closed.is_set() or not self.frames.empty()}

    def close(self):
        with self.close_lock:
            if self.closed.is_set():
                return
            self.closed.set()
        try:
            if self.proc.poll() is None:
                if os.name == "posix":
                    import signal
                    os.killpg(self.proc.pid, signal.SIGTERM)
                else:
                    self.proc.terminate()
                try:
                    self.proc.wait(timeout=2)
                except subprocess.TimeoutExpired:
                    if os.name == "posix":
                        os.killpg(self.proc.pid, signal.SIGKILL)
                    else:
                        self.proc.kill()
                    self.proc.wait(timeout=2)
        except (OSError, subprocess.TimeoutExpired):
            pass
        finally:
            if self.proc.poll() is not None:
                for pipe in (self.proc.stdin, self.proc.stdout):
                    try:
                        pipe.close()
                    except OSError:
                        pass


class Relay(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, address, token, command, cwd):
        super().__init__(address, Handler)
        self.token = token
        self.command = command
        self.cwd = cwd
        self.agent = None
        self.lock = threading.Lock()

    def service_actions(self):
        with self.lock:
            agent = self.agent
            if agent and time.monotonic() - agent.last > LEASE:
                self.agent = None
                agent.close()

    def server_close(self):
        if self.agent:
            self.agent.close()
        super().server_close()


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def setup(self):
        self.request.settimeout(10)
        super().setup()

    def reply(self, status, value):
        data = json.dumps(value, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def authorized(self):
        supplied = self.headers.get("Authorization", "")
        if hmac.compare_digest(supplied.encode(), ("Bearer " + self.server.token).encode()):
            return True
        self.reply(401, {"error": "UNAUTHORIZED"})
        return False

    def session(self):
        agent = self.server.agent
        if not agent or self.path != "/acp/session/" + agent.id:
            self.reply(404, {"error": "SESSION_NOT_FOUND"})
            return None
        agent.last = time.monotonic()
        return agent

    def do_POST(self):
        if not self.authorized():
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 <= length <= MAX_FRAME:
                self.reply(413, {"error": "FRAME_LIMIT"})
                return
            data = json.loads(self.rfile.read(length)) if length else {}
            if self.path == "/acp/session":
                with self.server.lock:
                    active = self.server.agent
                    if active and not active.closed.is_set():
                        self.reply(409, {"error": "HOST_BUSY"})
                        return
                    agent = Agent(self.server.command, self.server.cwd)
                    self.server.agent = agent
                self.reply(201, {"id": agent.id, "cwd": agent.cwd})
                return
            agent = self.session()
            if agent:
                agent.submit(data)
                self.reply(200, {"ok": True})
        except (ValueError, TypeError):
            self.reply(400, {"error": "INVALID_FRAME"})
        except OSError:
            self.reply(502, {"error": "AGENT_UNAVAILABLE"})

    def do_GET(self):
        if self.authorized():
            agent = self.session()
            if agent:
                self.reply(200, agent.poll())

    def do_DELETE(self):
        if self.authorized():
            with self.server.lock:
                agent = self.session()
                if agent:
                    self.server.agent = None
                    agent.close()
                    self.reply(200, {"ok": True})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace", required=True)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--cert")
    parser.add_argument("--key")
    parser.add_argument("--behind-proxy", action="store_true",
                        help="Plain loopback HTTP ONLY behind a trusted HTTPS reverse proxy")
    args = parser.parse_args()
    token = os.environ.get("KITT_ACP_TOKEN", "")
    if len(token) < 32 or any(c.isspace() for c in token):
        parser.error("Set KITT_ACP_TOKEN to a random secret of at least 32 characters")
    cwd = Path(args.workspace).resolve(strict=True)
    if not cwd.is_dir():
        parser.error("Workspace must be a directory")
    agy = shutil.which("agy")
    if not agy:
        parser.error("Install official Antigravity CLI and run agy acp --login first")
    if args.behind_proxy:
        if args.bind != "127.0.0.1" or args.cert or args.key:
            parser.error("--behind-proxy requires loopback and no local TLS options")
    elif not args.cert or not args.key:
        parser.error("TLS certificate and key required unless using loopback behind HTTPS proxy")
    with Relay((args.bind, args.port), token, [agy, "acp", "--sandbox"], cwd) as server:
        if not args.behind_proxy:
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.minimum_version = ssl.TLSVersion.TLSv1_2
            context.load_cert_chain(args.cert, args.key)
            server.socket = context.wrap_socket(server.socket, server_side=True)
        print("Antigravity ACP relay ready; workspace:", cwd, flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
