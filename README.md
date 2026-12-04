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

## Antigravity — official ACP agent (0.4.0)
The Android app is an ACP client, not an inference proxy. The official `agy acp --sandbox` process runs on a supported host under its normal Google account and model settings. Android phone builds of the CLI have not been established. See https://antigravity.google/docs/cli/acp/ and https://antigravity.google/docs/ide/extensions/acp.

On the host, install Antigravity CLI from Google's official instructions; run `agy acp --help` and `agy acp --login` interactively. Use a dedicated non-root account and a trusted disposable project for initial tests. Generate a relay token locally, then start the relay with a TLS certificate trusted by Android:

```sh
export KITT_ACP_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
python3 host/antigravity_acp.py --workspace /path/to/project --bind 0.0.0.0 --port 8765 --cert /path/to/fullchain.pem --key /path/to/privkey.pem
```

Alternatively use `--behind-proxy` with the default loopback bind and a trusted HTTPS reverse proxy on the host. Never expose plaintext relay traffic. Restrict network access to your private network/VPN. In the app choose **Antigravity — agente oficial (ACP)**, enter the HTTPS base URL (including port if needed) and the relay token; press Connect. No Google credentials leave the official runtime. Chat text, tool status and cancellation are relayed; one connection at a time, new session on reconnect. The host pins the workspace, denies client-side filesystem/terminal requests and permission prompts, and expires disconnected sessions after 120 s. The official sandbox flag is used, but this is not a comprehensive OS isolation boundary: preauthorized host rules, plugins and tools may still execute. Do not run as root or in a sensitive project. No phone files are synchronized. Model/permission pickers and resume are not implemented in this first ACP iteration. No third-party model entitlement is assumed. Real Google login, CLI interoperability and Android device testing are pending.

### 0.4.1
Searchable model selector replaces free-text model input. Fetch the catalog before connecting (remote ACP agents choose models on their host). Runtime construction now supports zero child workers without enabling retained agents. A copyable diagnostic report captures the operation, provider, model and exception traceback, excluding known credentials and common token patterns; OAuth verification does not include raw token bodies. Reports are bounded and in memory. Review reports before sharing. CI exercises actual runtime construction in a separate Linux process using the mobile configuration; this is not physical Android validation.

### 0.4.2 — native Responses tools and supervised files
The ChatGPT/Responses provider now sends native function definitions, waits for completed function-call events, and maps host receipts back to the corresponding call IDs. Textual imitations of tool calls are rejected rather than executed. The local Android runtime exposes a bounded workspace file surface (list/read/write only); shell, external paths, hidden paths and other operations are denied. A write requires an explicit approval dialog displaying path and full proposed contents. The host rereads and compares written bytes before reporting a verified receipt. Verified files can be viewed and exported through Android's document picker. This uses the existing KITT approval lifecycle: a successful approved write ends the current turn with its receipt; further work needs another prompt. The remote Antigravity relay remains unchanged. Native account inference and physical device validation are still required.

### 0.4.3 — browser OAuth callback resilience
Start the loopback listener on a dedicated thread before opening the browser, keep the app alive using a temporary user-initiated foreground service, and allow ten minutes to complete consent. The listener binds only to 127.0.0.1 and stops on success, cancellation or timeout; the foreground service stops when sign-in exits. No secrets are put into notification content or service intents. PKCE, state, nonce and signature validation remain unchanged. The service uses Android 14+ specialUse (requires review/declaration for Play distribution). If a device or VPN blocks loopback despite the listener, return to the app, start a fresh attempt and verify network/browser restrictions; actual OEM/device behavior still needs testing.

### 0.5.0 — projects, mobile workspace compatibility and slash menu
The Android file writer uses exclusive creation when hard links are refused, never replacing an unexpected target. This fallback is not crash-atomic. Project selection persists a list of isolated app-private workspaces; Open folder uses Android's Storage Access Framework, importing a bounded UTF-8 source snapshot (128 files, 16 MiB, depth 8; hidden and unsupported files skipped). The picker can create a device folder. New private projects can also be created in-app. External folders are not directly mounted or automatically synchronized: a verified new file can be published explicitly to the selected folder, while existing destinations require the system Save copy picker. Reopening a known project preserves its local changes, not a refreshed snapshot. Switching projects requires disconnection; credentials and project session IDs remain scoped. The slash menu lists actual trusted skill metadata and restricted file operations, filters by query, and inserts an explicit skill or tool request. Tool execution remains model-driven and approval-governed. Desktop shell, executable skills and remote ACP menus remain disabled. UI spacing, typography and shapes are compacted. Physical Android and OEM SAF behavior require validation.
