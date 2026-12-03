# KITT Agent APK

Experimental Android-native interface for the canonical KITT Agent, not a second agent implementation. Kotlin / Jetpack Compose + CPython 3.14 embedded by Chaquopy, ACP over bounded in-process queues. Android 10+, ARM64 and x86_64.

## Build
Install JDK 17, Gradle 8.13, Python 3.14, Android SDK platform 36 and build tools 36.0.0. Run:

    gradle --no-daemon :app:assembleDebug :app:lintDebug

The APK is app/build/outputs/apk/debug/app-debug.apk. GitHub Actions uploads a debug-signed artifact; no release signing key is required. The Agent is pinned at be4d4ac992382d43d2c7c3aaa713cac07c176706 and brings its pinned Protocol dependency. No root, Termux, Node, Chromium, Assistant or Reverse Proxy is bundled.

## Use
Enter a user-authorized HTTPS OpenAI-compatible API base URL, model identifier, and optional API key. The key lives only in the current session; endpoint and model are saved in private preferences. Session history is managed by KITT and resumed through ACP. The first build targets private-workspace read-only use, rejects approvals and does not claim desktop sandbox equivalence. No cleartext endpoints, broad storage permission, automatic background execution or arbitrary shell access are offered.

## Acceptance status
Source implementation; build and Android execution must be verified separately. Check startup and model streaming, reconnect after rotation, session recovery, cancellation, refusal, key lifecycle, and unsupported process isolation on a real Android device. Native Git, SAF project import/export, scoped write approvals, remote execution, standalone native memory daemon, Keystore persistence and advanced editor/review UI are not implemented. Do not use with sensitive projects until the runtime security and platform checks are complete.

## Workspace files (read-only)
Before connecting, select documents via Android's system document picker. Only explicit UTF-8 source/text files are copied into the app-owned workspace under `imports/` (64 files, 256 KiB each, no overwrite). Preview and remove the private copies without touching the original documents. Do not import secrets; files may become model context. This is a flat import workspace, not full Git checkout or directory synchronization.

## Provider selection
Native KITT adapters for OpenAI, Anthropic, Google Gemini, OpenRouter, Groq and DeepSeek use their pinned upstream official API base URLs and user-supplied keys. Select a provider and discover models or enter a model ID manually. Ollama, LM Studio, NodeXLM/openAI-compatible servers and authenticated KITT Reverse Proxy can use a user-configured HTTPS endpoint. A gateway must already be installed and authorized; the APK does not extract tokens or cookies from other apps, impersonate clients or implement subscription login. ChatGPT API billing is distinct from ChatGPT subscriptions. Antigravity/Codex require an authorized, compatible external integration; direct account login is not implemented. Changing provider or endpoint clears automatic session replay; API credentials remain session-only.

The selector has explicit ChatGPT (KITT gateway), Antigravity and Codex (external gateway) entries. The last two are transport presets, not a claim that an Antigravity/Codex server or native account login has been shipped. Supply the gateway's own credential and model ID; no provider passwords, cookies or session tokens are requested.

## Official ChatGPT account sign-in (experimental, 0.3.0)
Select ChatGPT — entrar com a conta, launch the system browser, approve access and return to KITT. Dynamic client registration uses OAuth authorization code + PKCE, loopback callback, state/nonce validation and RS256 identity verification against the official issuer's keys. Only a token with chatgpt.tokens.use.direct is accepted. Model discovery and inference use the public API (Responses, store=false), not web session cookies. The local registration and verified account subject are retained in app-private preferences; access tokens are session-only. Reauthorization is required after expiration or process restart. Native Responses tool calling and refresh-token persistence are not implemented; direct account mode is experimental and device/eligible-account validation is required. Antigravity/Codex gateway choices remain external, not direct account login.

### 0.3.1 sign-in diagnostics
The loopback callback only receives the pending authorization; Android's native HTTPS stack exchanges the code and retrieves official JWKS, without redirects or weakened certificate validation. A failed exchange retains the pending client registration but does not authorize the account. The UI displays bounded stage-specific error codes (token HTTP/TLS/network, JWKS, signature/claims or missing plan permission). No credentials are logged. JVM tests use synthetic signed identities; real-account validation is still required.

### 0.3.2: ChatGPT plan transport
Account-specific model discovery uses Android HTTPS and shows the exact HTTP stage/error code without raw response contents. The KITT adapter uses an explicit `openai-chatgpt-plan` protocol (no unsupported output cap or temperature, developer instead of system messages, completion event required). Only official OpenAI origins accept plan credentials. The UI distinguishes identity authorization from model catalog admission and requires an authorized model. Authentication, catalog and real inference on a device still require verification.
