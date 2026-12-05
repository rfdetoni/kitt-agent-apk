import unittest
from mobile_diagnostics import exception_report

class DiagnosticsTest(unittest.TestCase):
    def test_traceback_redacts_credentials(self):
        try:
            raise ValueError("worker capacity invalid; Bearer secret-token; api_key=abc123; exact-credential")
        except ValueError as exc:
            value = exception_report(exc, "exact-credential")
        self.assertIn("ValueError", value)
        self.assertIn("worker capacity invalid", value)
        self.assertIn("test_traceback_redacts_credentials", value)
        for credential in ("secret-token", "abc123", "exact-credential"):
            self.assertNotIn(credential, value)
