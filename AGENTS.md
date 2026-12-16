# Kelpi development

Kelpi is a native Android client for herdr-core. The starter app previews a draft message locally. It does not connect to herdr-core yet.

Read the [product requirements](docs/requirements.md) before changing product behavior. Use the [roadmap](docs/roadmap.md) to find the next milestone and its completion criteria.

## Set up and run

1. Review the [Android SDK license](https://developer.android.com/studio/terms). Enter the shell only if you accept the license.
2. Run `nix develop` from the repository root. The shell installs the Git pre-commit hook unless you use a custom Git hooks path. Commit from inside the shell so the hook can use its tools.
3. Publish the pinned SDK from a local herdr-kt Git repository: `scripts/publish-herdr-kt.sh /path/to/herdr-kt`. The script archives commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`, applies the committed `gradle/herdr-kt/0001-bound-ssh-open.patch` if present, and publishes to the ignored `.herdr-maven` directory. The patch path must match the Git checkout's HEAD. The publisher and Gradle check the base commit, patch SHA-256, and publication SHA-256 before reuse. If validation fails, stop any builds and publishers, move `.herdr-maven` aside, and run the script again. The snapshot version alone is not the pin.
4. Start an Android emulator or connect a device with USB debugging enabled.
5. Run `./gradlew :app:installDebug`, then open **Kelpi** on the device.

Nix provides JDK 17, Python 3, Android SDK 36, and the Git hook runner. On `aarch64-linux`, the shell does not bundle an Android SDK. Configure a working SDK and toolchain separately, or use an `x86_64-linux` host for Android builds and tests.

Use trusted Kelpi and SDK checkouts, including their parent directories and Git metadata. The patch path cannot contain symlinks below the Kelpi checkout root. The publication receipt is unsigned. It checks local consistency, not authenticity, so use a trusted `.herdr-maven` directory.

The SDK publish needs the same Android SDK and JDK as the app and may download dependencies. Once published and cached, the local Maven repository can be used offline. The Gradle wrapper pins Gradle. Gradle manages and locks the build plugins, Kotlin and Compose libraries, and project checks. The first Gradle run needs network access to download its dependencies.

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

## Update dependencies

[Dependabot](.github/dependabot.yml) checks GitHub Actions, Gradle dependencies and the wrapper, and Nix flake inputs weekly.

- When Dependabot updates a locked action, it updates [`.github/workflows/actions.lock`](.github/workflows/actions.lock) in the same pull request. When you add or edit a workflow yourself, run `gh actions-lock` and commit the workflow and lockfile together. CI runs `gh actions-lock --verify`.
- For Gradle updates, review the lockfile diff. The hosted updater cannot publish the pinned SDK, and it does not handle `buildscript-gradle.lockfile` or `app/gradle-production-terminal.lockfile`. Publish the SDK locally and refresh the affected Gradle configurations with `--write-locks`. Follow the [production renderer instructions](docs/evidence/s04-view/README.md#opt-in-to-production-packaging) when shared app dependencies change. Run the Gradle checks above before merging.
- For `flake.lock` updates, run `nix flake check --all-systems --no-build`. Dependabot advances the inputs on their configured refs. Change refs in `flake.nix` yourself when switching branches or tags.

Update the locally published herdr-kt SDK and the pinned terminal renderer separately. Dependabot does not manage those pins.

## Open decisions

- Which checks must pass before a pull request can merge?
