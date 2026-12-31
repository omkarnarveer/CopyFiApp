# Contributing to CopyFi

Thanks for your interest in improving CopyFi!

## Development Workflow

1. Fork the repository and create a feature or fix branch from `main`.
2. Keep changes focused and consistent with the existing Kotlin, Jetpack Compose, and Material 3 style.
3. Avoid adding unnecessary runtime permissions or non-null assertions (`!!`) — prefer explicit null checks and safe error handling.
4. Add or update unit/integration tests for protocol, storage, security, or state-mapper changes.

## Before Opening a Pull Request

Run the verification suite locally:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleDebug
```

Confirm that:
- All unit tests pass.
- Lint reports `0 errors`.
- No secrets, keystores (`*.jks`, `*.keystore`), `keystore.properties`, or `local.properties` are staged.
