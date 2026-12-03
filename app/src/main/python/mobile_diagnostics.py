"""Bounded diagnostics, excluding credentials and frame locals."""
import re
import traceback

_PATTERNS = (
    r"(?i)Bearer[ \t]+[^\s,;]+",
    r"(?i)(?:access_token|refresh_token|id_token|api[_-]?key|authorization|code_verifier|client_secret|password|secret)\s*[\"']?\s*[:=]\s*[\"']?[^\s,;}\"']+",
    r"https?://[^\s<>\"']+\?[^\s<>\"']+",
    r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+",
    r"sk-[A-Za-z0-9_-]{10,}",
)


def exception_report(exc, secret=""):
    # Stack frames and chained exception types/messages, never locals.
    value = "".join(traceback.TracebackException.from_exception(
        exc, limit=80, capture_locals=False
    ).format())[:128 * 1024]
    if secret:
        value = value.replace(secret, "[REDACTED]")
    for pattern in _PATTERNS:
        value = re.sub(pattern, "[REDACTED]", value)
    return value[:24 * 1024]
