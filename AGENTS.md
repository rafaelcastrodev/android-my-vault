# Instructions for coding agents

Read and follow [`CLAUDE.md`](CLAUDE.md), [`SPEC_Vault_Android.md`](SPEC_Vault_Android.md),
[`README.md`](README.md), and every ADR in [`docs/adr/`](docs/adr/README.md)
before changing this project. `SPEC.md` in the prompt template means
`SPEC_Vault_Android.md`.

Work only on the requested milestone. Present options and a recommendation
for unspecified architecture or security decisions, and wait for the user's
approval before implementing those decisions, as required by `CLAUDE.md`.

Stay on `main`; do not create another branch without permission. Use
Conventional Commits, one per completed milestone, without AI coauthorship.
Use a neutral tone. Code, comments, configuration, and commits are in English;
UI strings are in Brazilian Portuguese in `res/values/strings.xml`.

## Windows environment

The environment section of `CLAUDE.md` describes the previous Linux machine.
Discover the actual Windows JDK and SDK locations; do not reuse Linux paths.
Use `.\gradlew.bat` in PowerShell and the SDK's `platform-tools\adb.exe`.
The required completion checks remain `spotlessCheck check assembleRelease`
and, for Android changes, `connectedDebugAndroidTest`.

Before installing, check signing compatibility with the existing app. Never
uninstall the app or clear its data to resolve a signature mismatch: this
destroys the Vault and its Keystore keys. Instrumented tests using
`VaultTestRule` also recreate and delete the app's real debug Vault; establish
that the target installation is disposable before running them. Use user 0
on the reference device, not profile 11.

Preserve golden `.bin` files byte for byte. Follow `.editorconfig` for text
files and avoid unrelated line-ending changes.
