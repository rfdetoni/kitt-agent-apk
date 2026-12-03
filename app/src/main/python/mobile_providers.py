"""Android provider selection uses the upstream catalog and transport adapters."""
import json
from urllib.parse import urlsplit


DIRECT = ("openai", "anthropic", "gemini", "openrouter", "groq", "deepseek")
REMOTE = ("kitt-reverse-proxy", "ollama", "lmstudio", "custom")


def provider_options():
    from kitt.llm.catalog import BUILTIN_PROVIDERS
    catalog = {item.id: item for item in BUILTIN_PROVIDERS}
    items = [
        {"id": pid, "name": catalog[pid].name, "endpoint": catalog[pid].base_url,
         "editable": False, "requires_key": True}
        for pid in DIRECT
    ]
    names = {
        "kitt-reverse-proxy": "KITT Reverse Proxy / contas autorizadas",
        "ollama": "Ollama", "lmstudio": "LM Studio",
        "custom": "OpenAI-compatible / NodeXLM / gateway externo",
    }
    items.extend({"id": pid, "name": names[pid], "endpoint": "",
                  "editable": True, "requires_key": pid == "kitt-reverse-proxy"}
                 for pid in REMOTE)
    return json.dumps(items, ensure_ascii=False)


def resolve_provider(provider, endpoint, secret):
    from kitt.llm.catalog import BUILTIN_PROVIDERS
    catalog = {item.id: item for item in BUILTIN_PROVIDERS}
    if provider not in DIRECT + REMOTE:
        raise ValueError("Unsupported provider")
    endpoint = endpoint.strip().rstrip("/")
    url = urlsplit(endpoint)
    if (url.scheme != "https" or not url.hostname or url.username or
            url.password or url.query or url.fragment):
        raise ValueError("HTTPS endpoint required")
    if provider in DIRECT:
        official = catalog[provider].base_url.rstrip("/")
        if endpoint != official:
            raise ValueError("Official endpoint required for direct provider")
    if provider in DIRECT + ("kitt-reverse-proxy",) and not secret.strip():
        raise ValueError("API key required")
    protocol = "openai-compatible" if provider == "custom" else catalog[provider].protocol
    backend = "mobile-custom" if provider == "custom" else provider
    return backend, protocol, endpoint


def discover(provider, endpoint, secret):
    from kitt.llm.registry import ProviderRegistry
    from kitt.llm.endpoint_security import ProviderEndpointTrustStore
    backend, protocol, endpoint = resolve_provider(provider, endpoint, secret)
    # User explicitly requested discovery for this origin. Use the upstream
    # transport directly so remote gateway credentials are not dropped by the
    # desktop registry's local-service discovery shortcut.
    ProviderEndpointTrustStore().trust(backend, endpoint)
    adapter = ProviderRegistry().get_adapter_for_protocol(protocol)
    result = adapter.list_models(base_url=endpoint, api_key=secret or None, timeout=10.0)
    return json.dumps({"status": result.status.value,
                       "models": [{"id": item.id, "name": item.name}
                                  for item in result.models[:500]]}, ensure_ascii=False)
