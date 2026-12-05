import unittest
from mobile_providers import resolve_provider


class ProviderTests(unittest.TestCase):
    def test_official_endpoint_and_key_required(self):
        self.assertEqual(resolve_provider("openai", "https://api.openai.com", "secret")[1],
                         "openai-chat-completions")
        for endpoint in ("https://evil.example", "http://api.openai.com",
                         "https://api.openai.com@evil.example", "https://api.openai.com?key=x"):
            with self.assertRaises(ValueError):
                resolve_provider("openai", endpoint, "secret")
        with self.assertRaises(ValueError):
            resolve_provider("openai", "https://api.openai.com", "")

    def test_chatgpt_account_requires_official_origin(self):
        self.assertEqual(resolve_provider("chatgpt-account", "https://api.openai.com", "token"),
                         ("openai", "openai-chatgpt-plan", "https://api.openai.com"))
        for endpoint, token in (("https://other.example", "token"), ("https://api.openai.com", "")):
            with self.assertRaises(ValueError):
                resolve_provider("chatgpt-account", endpoint, token)

    def test_gateway_and_custom_protocols(self):
        self.assertEqual(resolve_provider("kitt-reverse-proxy", "https://gateway.example", "key")[1],
                         "kitt-reverse-proxy")
        self.assertEqual(resolve_provider("custom", "https://node.example/v1", "")[1],
                         "openai-compatible")
        self.assertEqual(resolve_provider("chatgpt-gateway", "https://gateway.example", "key")[:2],
                         ("kitt-reverse-proxy", "kitt-reverse-proxy"))
        for provider in ("antigravity-gateway", "codex-gateway"):
            self.assertEqual(resolve_provider(provider, "https://gateway.example/v1", "key")[1],
                             "openai-compatible")
            with self.assertRaises(ValueError):
                resolve_provider(provider, "https://gateway.example", "")
        for provider in ("antigravity", "chatgpt", "unknown"):
            with self.assertRaises(ValueError):
                resolve_provider(provider, "https://gateway.example", "key")


if __name__ == "__main__":
    unittest.main()
