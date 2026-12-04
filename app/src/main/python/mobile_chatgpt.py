"""Official local OAuth registration for ChatGPT plan usage.

The caller validates the ID token signature and claims before accepting credentials.
No token or callback URL is logged.
"""
import base64
import hashlib
import hmac
import json
import re
import secrets
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer


AUTH = "https://auth.openai.com"
RESOURCE = "https://api.openai.com/v1"
SCOPE = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
CALLBACK_TIMEOUT_SECONDS = 600


class SignInError(RuntimeError):
    pass


class SignIn:
    def __init__(self, host_id, client_id=""):
        if not re.fullmatch(r"urn:uuid:[0-9a-f-]{36}", host_id):
            raise ValueError("Invalid host identifier")
        self.client_id = client_id
        self.state = secrets.token_urlsafe(32)
        self.nonce = secrets.token_urlsafe(32)
        self.verifier = secrets.token_urlsafe(48)
        self.cancelled = threading.Event()
        self.result = None
        self.done = threading.Event()
        self.ready = threading.Event()
        self.listener_error = False
        owner = self

        class Callback(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def setup(self):
                self.request.settimeout(3)
                super().setup()

            def do_GET(self):
                parts = urllib.parse.urlsplit(self.path)
                if parts.path != "/auth/callback" or len(self.path) > 16384:
                    self.send_error(404)
                    return
                try:
                    query = urllib.parse.parse_qs(parts.query, max_num_fields=20)
                except ValueError:
                    self.send_error(400)
                    return
                state = query.get("state", [])
                if (len(state) != 1 or
                        not hmac.compare_digest(state[0], owner.state)):
                    self.send_error(400)
                    return
                if any(len(values) != 1 for values in query.values()):
                    self.send_error(400)
                    return
                owner.result = {name: values[0] for name, values in query.items()}
                if owner.result.get("error"):
                    body = b"Authorization not granted. Return to KITT Agent for details."
                else:
                    body = b"Authorization received. Return to KITT Agent to finish sign-in."
                self.send_response(200)
                self.send_header("Content-Type", "text/plain; charset=utf-8")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Referrer-Policy", "no-referrer")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        self.server = HTTPServer(("127.0.0.1", 0), Callback)
        self.server.timeout = 0.5
        self.redirect = f"http://127.0.0.1:{self.server.server_port}/auth/callback"
        params = {
            "client_id": client_id or "dynamic_agent_client",
            "ext_agent_host_id": host_id,
            "response_type": "code", "redirect_uri": self.redirect,
            "scope": SCOPE, "resource": RESOURCE, "state": self.state,
            "nonce": self.nonce, "code_challenge_method": "S256",
            "code_challenge": base64.urlsafe_b64encode(
                hashlib.sha256(self.verifier.encode("ascii")).digest()
            ).decode("ascii").rstrip("="),
        }
        if not client_id:
            params["agent_name_hint"] = "KITT Agent"
        self.url = AUTH + "/api/accounts/authorize?" + urllib.parse.urlencode(params)
        # Serve immediately, independently of the coroutine waiting for the code.
        self.worker = threading.Thread(target=self._listen, name="kitt-oauth-callback", daemon=True)
        self.worker.start()
        if not self.ready.wait(5):
            self.cancel()
            raise SignInError("CALLBACK_LISTENER_START_TIMEOUT")

    def _listen(self):
        try:
            deadline = time.monotonic() + CALLBACK_TIMEOUT_SECONDS
            self.ready.set()
            while not self.cancelled.is_set() and self.result is None and time.monotonic() < deadline:
                self.server.handle_request()
        except Exception:
            self.listener_error = True
        finally:
            self.server.server_close()
            self.done.set()

    def authorization_url(self):
        return self.url

    def cancel(self):
        self.cancelled.set()

    def finish(self):
        try:
            self.done.wait(CALLBACK_TIMEOUT_SECONDS + 10)
            if self.cancelled.is_set():
                raise SignInError("CANCELLED")
            if self.listener_error:
                raise SignInError("CALLBACK_LISTENER_FAILURE")
            if self.result is None:
                raise SignInError("CALLBACK_TIMEOUT")
            callback = self.result
            if callback.get("error"):
                code = callback["error"]
                raise SignInError("AUTH_DENIED" if code == "access_denied" else "AUTH_CALLBACK_ERROR")
            issued = callback.get("client_id") or self.client_id
            if not issued or (self.client_id and issued != self.client_id):
                raise SignInError("CLIENT_MISMATCH")
            if not re.fullmatch(r"oaiapp_[A-Za-z0-9_-]{1,512}", issued):
                raise SignInError("INVALID_CLIENT")
            code = callback.get("code", "")
            if not code or len(code) > 8192:
                raise SignInError("INVALID_CODE")
            return json.dumps({"client_id": issued, "nonce": self.nonce,
                               "form": urllib.parse.urlencode({
                "grant_type": "authorization_code", "client_id": issued,
                "code": code, "code_verifier": self.verifier,
                "redirect_uri": self.redirect, "resource": RESOURCE,
            })})
        except SignInError as exc:
            return json.dumps({"error": str(exc)})
        except Exception:
            return json.dumps({"error": "NETWORK_OR_PROTOCOL"})
        finally:
            self.cancel()


def begin(host_id, client_id=""):
    return SignIn(host_id, client_id)
