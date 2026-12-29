# Kelpi

A native Android client for herdr-core with chat and terminal access. The goal is to coordinate parallel coding agents in Herdr App spaces.

> [!IMPORTANT]
> Kelpi is in early development and is not yet ready for use.

## APK downloads

Download signed prerelease APKs from [GitHub Releases](https://github.com/yDog-1/kelpi/releases). Check the [compatibility notes](docs/compatibility.md) before upgrading.

### Test a pull request

The **PR debug APK** workflow builds an ordinary debug APK from the merge candidate when a pull request is opened, reopened, or updated with new commits. The build includes the pinned production terminal renderer and excludes the test fixture. It uses no release signing material.

Install previews only from pull requests you trust. Use a disposable emulator or test device with no data you need to keep. Hosted runners can use different debug keys across runs. Preview APKs share Kelpi's app ID and cannot update an installation signed with a different key, including another preview.

1. Sign in to GitHub. Open the **Checks** tab on the pull request and find the successful **PR debug APK** run for the current revision.
2. In the workflow run summary, under **Artifacts**, download `kelpi-pr-N-debug`, where `N` is the pull request number. The ZIP is retained for 14 days.
3. Extract the APK from the ZIP and install it on the test device or emulator.

If the run is missing, check for merge conflicts. For a pull request from a fork, a maintainer may need to approve the run.

For an optional local source build, follow the [development setup](AGENTS.md#set-up-and-run). Ordinary debug and release builds require a separately bootstrapped production renderer publication.

## Overview

Kelpi brings your remote AI coding agents to Android,
providing a mobile-friendly chat interface while retaining
access to the underlying terminal.

Built with Kotlin and Jetpack Compose, Kelpi connects to
herdr-core over SSH using herdr-kt.

## Product priorities

The one-host baseline connects to Core over SSH with `hc connect`. Structured Pi chat uses a host extension and SSH Unix socket forwarding. The ordinary app can open existing Core terminals. See the [host setup guide](host/README.md).

Kelpi can browse existing Herdr App Spaces and switch between live Pi chats while another agent is responding. Creating Spaces, starting agents in Spaces, and push notifications are not available. The [next milestone](docs/roadmap.md#4-parallel-implementation-in-herdr-app-spaces) aims to coordinate two agents in shared Spaces and return to the right agent from a push notification. See the [compatibility notes](docs/compatibility.md#kelpi-030) for tested configurations.

## Terminal shortcuts

In a terminal, tap **Edit keys** to show or hide shortcuts or use the arrows to reorder them. Kelpi saves the layout for all terminals on this installation. **Reset to defaults** restores all four keys in the order shown below. Editing the layout does not send terminal input.

| Default key | Bytes sent per tap (hex) |
| --- | --- |
| Esc | `1B` |
| Tab | `09` |
| Ctrl+C | `03` |
| Ctrl+D | `04` |

Shortcut taps send these bytes directly to the selected terminal without submitting keyboard preedit or **Paste text**. What each byte does depends on the program running in the terminal.

## Technology Stack

- Kotlin
- Jetpack Compose
- [herdr-kt](https://github.com/yDog-1/herdr-kt)

## Naming

Kelpi is named after the Australian Kelpie, a herding dog
known for its intelligence and agility.

The name follows the naming convention of herdr by dropping
the final "e" from "Kelpie".

## License

Licensed under the [Apache License 2.0](LICENSE).
