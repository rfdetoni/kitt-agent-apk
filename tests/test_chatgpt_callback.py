import json
import urllib.error
import urllib.parse
import urllib.request
import unittest
from unittest.mock import patch

import mobile_chatgpt

HOST = "urn:uuid:12345678-1234-1234-1234-123456789012"


class CallbackTests(unittest.TestCase):
    def test_listener_is_available_before_finish_and_rejects_wrong_state(self):
        attempt = mobile_chatgpt.begin(HOST)
        try:
            with self.assertRaises(urllib.error.HTTPError) as rejected:
                urllib.request.urlopen(attempt.redirect + "?state=wrong&code=bad", timeout=3)
            self.assertEqual(rejected.exception.code, 400)
            params = urllib.parse.urlencode(dict(state=attempt.state, code="synthetic",
                                                  client_id="oaiapp_test"))
            with urllib.request.urlopen(attempt.redirect + "?" + params, timeout=3) as response:
                self.assertEqual(response.status, 200)
            result = json.loads(attempt.finish())
            self.assertEqual(result["client_id"], "oaiapp_test")
            form = urllib.parse.parse_qs(result["form"])
            self.assertEqual(form["redirect_uri"], [attempt.redirect])
            self.assertEqual(form["code_verifier"], [attempt.verifier])
            self.assertEqual(form["code"], ["synthetic"])
            self.assertTrue(attempt.done.is_set())
        finally:
            attempt.cancel()

    def test_cancel_closes_listener(self):
        attempt = mobile_chatgpt.begin(HOST)
        attempt.cancel()
        self.assertEqual(json.loads(attempt.finish())["error"], "CANCELLED")
        self.assertTrue(attempt.done.is_set())

    def test_timeout_has_specific_diagnostic(self):
        with patch.object(mobile_chatgpt, "CALLBACK_TIMEOUT_SECONDS", 0.1):
            attempt = mobile_chatgpt.begin(HOST)
            self.assertEqual(json.loads(attempt.finish())["error"], "CALLBACK_TIMEOUT")
            self.assertTrue(attempt.done.is_set())

    def test_denial_does_not_exchange_code(self):
        attempt = mobile_chatgpt.begin(HOST)
        try:
            params = urllib.parse.urlencode(dict(state=attempt.state, error="access_denied"))
            with urllib.request.urlopen(attempt.redirect + "?" + params, timeout=3) as response:
                self.assertEqual(response.status, 200)
            self.assertEqual(json.loads(attempt.finish())["error"], "AUTH_DENIED")
        finally:
            attempt.cancel()
