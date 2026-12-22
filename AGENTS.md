# Kelpi development

Kelpi is a native Android client for herdr-core. The ordinary launcher sets up a saved SSH host and connects to Core for structured chat. Terminal view requires the optional production renderer.

Read the [product requirements](docs/requirements.md) before changing product behavior. Use the [roadmap](docs/roadmap.md) to find the next milestone and its completion criteria.

## Set up and run

1. Review the [Android SDK license](https://developer.android.com/studio/terms). Enter the shell only if you accept the license.
2. Run `nix develop` from the repository root. The shell installs the Git pre-commit hook unless you use a custom Git hooks path. Commit from inside the shell so the hook can use its tools.
3. Start an Android emulator or connect a device with USB debugging enabled.
4. Run `./gradlew :app:installDebug`, then open **Kelpi** on the device.

Nix provides JDK 17, Python 3, Android SDK 36, and the Git hook runner. On `aarch64-linux`, the shell does not bundle an Android SDK. Configure a working SDK and toolchain separately, or use an `x86_64-linux` host for Android builds and tests.

Gradle downloads the pinned herdr-kt Android artifact from Maven Central. You do not need an SDK checkout or local Maven publication. The first Gradle run needs network access to download the wrapper distribution, plugins, and dependencies.

Some older probes in `docs/evidence/` still use the local publisher to reproduce historical results. Do not run it to set up the app.

## Run checks

| Task | Command |
| --- | --- |
| Format Kotlin | `./gradlew ktlintFormat` |
| Check Kotlin formatting and style | `./gradlew ktlintCheck` |
| Run local unit tests | `./gradlew :app:testDebugUnitTest` |
| Build a debug APK | `./gradlew :app:assembleDebug` |
| Evaluate all four Nix systems without building | `nix flake check --all-systems --no-build` |

The optional [terminal development build](docs/evidence/s04-view/README.md) uses a separately bootstrapped renderer. Ordinary app builds do not need it or an NDK. Build the [fixture](docs/evidence/d01/README.md) in a separate Gradle invocation from any `kelpiTerminal`, `kelpiS05`, `kelpiS06`, or `kelpiProductionTerminal` opt-in set to `true`. Those flags may be unset or `false` in a fixture invocation. The S03 fixture simulates terminal actions without remote interaction.

The pre-commit hook checks Nix formatting when `flake.nix` changes. It also checks Kotlin style and runs the local unit tests. The tests run once per commit, without filenames or an Android device. If you use a custom Git hooks path, run the checks above directly.

On `aarch64-linux` without a working Android toolchain, use `SKIP=gradle git commit` to run the Nix hook without the Gradle checks.

The sandboxed Nix check runs the Nix formatting hook only. Run the Gradle checks in the development shell so Gradle can download dependencies.

## Release

See the [APK distribution guide](docs/releasing.md) for release authorization, signing, and verification.

## Update dependencies

[Dependabot](.github/dependabot.yml) checks GitHub Actions, Gradle dependencies and the wrapper, and Nix flake inputs weekly.

- When Dependabot updates a locked action, it updates [`.github/workflows/actions.lock`](.github/workflows/actions.lock) in the same pull request. When you add or edit a workflow yourself, run `gh actions-lock` and commit the workflow and lockfile together. CI runs `gh actions-lock --verify`.
- For Gradle updates, review the lockfile diff. The hosted updater does not handle `buildscript-gradle.lockfile` or `app/gradle-production-terminal.lockfile`. Refresh the affected Gradle configurations with `--write-locks`. Follow the [production renderer instructions](docs/evidence/s04-view/README.md#opt-in-to-production-packaging) when shared app dependencies change. Run the Gradle checks above before merging.
- For `flake.lock` updates, run `nix flake check --all-systems --no-build`. Dependabot advances the inputs on their configured refs. Change refs in `flake.nix` yourself when switching branches or tags.

Dependabot can propose updates to the published herdr-kt dependency. Update the pinned terminal renderer separately.

## Open decisions

- Which checks must pass before a pull request can merge?
