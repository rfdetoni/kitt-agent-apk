# KITT Agent APK 0.1.1

Experimental Android-native interface for the canonical KITT Agent, not a second agent implementation. Kotlin / Jetpack Compose + CPython 3.14 embedded by Chaquopy, ACP over bounded in-process queues. Android 10+, ARM64 and x86_64.

## Build
Install JDK 17, Gradle 8.13, Python 3.14, Android SDK platform 36 and build tools 36.0.0. Run:

    gradle --no-daemon :app:assembleDebug :app:lintDebug

The APK is app/build/outputs/apk/debug/app-debug.apk. GitHub Actions uploads a debug-signed artifact; no release signing key is required. The Agent CLI 2.0.1 is pinned to immutable main commit `a467ecef52dbb858b9e61ca052c42d370ebe469a`. Its Protocol dependency is resolved by the Python package installer; Android build and device validation remain separate. No root, Termux, Node, Chromium, Assistant or Reverse Proxy is bundled.

## Use
Enter a user-authorized HTTPS OpenAI-compatible API base URL, model identifier, and optional API key. The key lives only in the current session; endpoint and model are saved in private preferences. Session history is managed by KITT and resumed through ACP. The first build targets private-workspace read-only use, rejects approvals and does not claim desktop sandbox equivalence. No cleartext endpoints, broad storage permission, automatic background execution or arbitrary shell access are offered.

## Acceptance status
Source implementation; build and Android execution must be verified separately. Check startup and model streaming, reconnect after rotation, session recovery, cancellation, refusal, key lifecycle, and unsupported process isolation on a real Android device. Native Git, SAF project import/export, scoped write approvals, remote execution, standalone native memory daemon, Keystore persistence and advanced editor/review UI are not implemented. Do not use with sensitive projects until the runtime security and platform checks are complete.
