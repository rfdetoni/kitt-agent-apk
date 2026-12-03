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
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, HTTPServer

from kitt.llm.http_security import secure_urlopen

AUTH = "https://auth.openai.com"
RESOURCE = "https://api.openai.com/v1"
SCOPE = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"


class SignInError(RuntimeError):
    pass


def _request_json(url, fields=None):
    req = urllib.request.Request(
        url,
        data=urllib.parse.urlencode(fields).encode("ascii") if fields is not None else None,
        headers={"Accept": "application/json",
                 **({"Content-Type": "application/x-www-form-urlencoded"} if fields is not None else {})},
    )
    try:
        with secure_urlopen(req, timeout=15, max_body_bytes=1024 * 1024) as response:
            data = json.loads(response.read())
            if not isinstance(data, dict):
                raise SignInError("INVALID_RESPONSE")
            return data
    except urllib.error.HTTPError as exc:
        raise SignInError("HTTP_" + str(exc.code)) from None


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
                query = urllib.parse.parse_qs(parts.query, max_num_fields=20)
                state = query.get("state", [])
                if (len(state) != 1 or
                        not hmac.compare_digest(state[0], owner.state)):
                    self.send_error(400)
                    return
                if any(len(values) != 1 for values in query.values()):
                    self.send_error(400)
                    return
                owner.result = {name: values[0] for name, values in query.items()}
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

    def authorization_url(self):
        return self.url

    def cancel(self):
        self.cancelled.set()

    def finish(self):
        try:
            deadline = time.monotonic() + 180
            while not self.cancelled.is_set() and self.result is None and time.monotonic() < deadline:
                self.server.handle_request()
            if self.cancelled.is_set():
                raise SignInError("CANCELLED")
            if self.result is None:
                raise SignInError("TIMEOUT")
            callback = self.result
            if callback.get("error"):
                raise SignInError("AUTH_DENIED")
            issued = callback.get("client_id") or self.client_id
            if not issued or (self.client_id and issued != self.client_id):
                raise SignInError("CLIENT_MISMATCH")
            if not re.fullmatch(r"oaiapp_[A-Za-z0-9_-]{1,512}", issued):
                raise SignInError("INVALID_CLIENT")
            code = callback.get("code", "")
            if not code or len(code) > 8192:
                raise SignInError("INVALID_CODE")
            token = _request_json(AUTH + "/api/accounts/oauth/token", {
                "grant_type": "authorization_code", "client_id": issued,
                "code": code, "code_verifier": self.verifier,
                "redirect_uri": self.redirect, "resource": RESOURCE,
            })
            # Kotlin verifies signed identity before storing or using access_token.
            jwks = _request_json(AUTH + "/.well-known/jwks.json")
            return json.dumps({"client_id": issued, "nonce": self.nonce,
                               "token": token, "jwks": jwks})
        except SignInError as exc:
            return json.dumps({"error": str(exc)})
        except Exception:
            return json.dumps({"error": "NETWORK_OR_PROTOCOL"})
        finally:
            self.server.server_close()


def begin(host_id, client_id=""):
    return SignIn(host_id, client_id)
