# Kelpi development

Kelpi is a native Android client for herdr-core. The ordinary launcher sets up a saved SSH host and connects to Core for structured chat. Ordinary debug and release builds include the pinned production terminal renderer.

Read the [product requirements](docs/requirements.md) before changing product behavior. Use the [roadmap](docs/roadmap.md) to find the next milestone and its completion criteria.

## Set up and run

1. Review the [Android SDK license](https://developer.android.com/studio/terms). Enter the shell only if you accept the license.
2. Before entering the Nix shell, prepare `.terminal-renderer-release/` on x86-64 Linux using the [renderer bootstrap instructions](docs/evidence/s04-view/README.md#prepare-the-production-renderer). Use a separately configured Android SDK with the pinned NDK and CMake, and JDK 21. Do not install SDK components into the read-only Nix SDK. The bootstrap's `--release` flag selects the renderer AAR variant; it does not sign Kelpi.
3. Run `nix develop` from the repository root. The app build uses the prepared renderer publication. The shell installs the Git pre-commit hook unless you use a custom Git hooks path. Commit from inside the shell so the hook can use its tools.
4. Start an Android emulator or connect a device with USB debugging enabled.
5. Run `./gradlew :app:installDebug`, then open **Kelpi** on the device.

Nix provides JDK 17, Python 3, Android SDK 36, and the Git hook runner. On `aarch64-linux`, the shell does not bundle an Android SDK. Configure a working SDK and toolchain separately, or use an `x86_64-linux` host for Android builds and tests.

Gradle downloads the pinned herdr-kt Android artifact from Maven Central. You do not need a herdr-kt SDK checkout or local herdr-kt Maven publication. The terminal renderer publication is required separately. The first Gradle run needs network access to download the wrapper distribution, plugins, and dependencies.

Some older probes in `docs/evidence/` still use the local publisher to reproduce historical results. Do not run it to set up the app.

## Run checks

| Task | Command |
| --- | --- |
| Format Kotlin | `./gradlew ktlintFormat` |
| Check Kotlin formatting and style | `./gradlew ktlintCheck` |
| Run product unit tests | `./gradlew :app:testDebugUnitTest` |
| Run renderer-free JVM unit tests | `./gradlew -PkelpiJvmOnly=true :app:testJvmUnitTest` |
| Build a debug APK | `./gradlew :app:assembleDebug` |
| Evaluate all four Nix systems without building | `nix flake check --all-systems --no-build` |

Ordinary `assembleDebug` and `assembleRelease` require a valid pinned release renderer publication; missing or invalid prerequisites fail the build, with no implicit renderer-free fallback. After publication, app builds do not need an NDK. The [terminal development variants](docs/evidence/s04-view/README.md) use a separate development renderer publication. Run the [fixture](docs/evidence/d01/README.md), JVM-only tests, and development variants in separate Gradle invocations from ordinary APK builds; these modes do not produce an ordinary APK. The S03 fixture simulates terminal actions without remote interaction.

The pre-commit hook checks Nix formatting when `flake.nix` changes. It also checks Kotlin style and runs the renderer-free JVM unit tests. The tests run once per commit, without filenames or an Android device. If you use a custom Git hooks path, run the checks above directly.

On `aarch64-linux` without a working Android toolchain, use `SKIP=gradle git commit` to run the Nix hook without the Gradle checks.

The sandboxed Nix check runs the Nix formatting hook only. Run the Gradle checks in the development shell so Gradle can download dependencies.

## Verify a pull request

Before implementation, write one or two observable acceptance criteria in the [PR template](.github/pull_request_template.md). Name the action and expected result. Require an internal call order only if it is necessary to guarantee observable behavior.

Example from [#188](https://github.com/yDog-1/kelpi/issues/188): Tap **Send** for a Pi that has lost Space membership. Kelpi shows the membership error, delivers zero prompts, and keeps the exact draft.

Record the CI runs, targeted results, and any checks you did not run. Merge only when the current PR HEAD passes required CI and the acceptance checks, and meets all other applicable merge requirements.

Defer only independent supplemental checks, such as another device or keyboard when neither is needed to establish acceptance. Link an issue with reproduction steps and an observable pass condition. Do not defer required CI, a known defect in the change, the main behavior, or checks for wrong sends, wrong connections, or key handling. A follow-up issue does not satisfy a release requirement.

For W01 stale sends and Inbox replacement, use the [ordinary APK replay](docs/evidence/android-replay/README.md).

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
