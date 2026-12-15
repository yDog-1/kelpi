# S04 Android terminal view

This standalone Compose app attaches to an existing herdr-core terminal over SSH. The driver starts a shell before it launches the app. It types a shell command, runs an alternate-screen TUI, selects an item with Down, and changes the pane width. It then detaches, reattaches, and returns to the original shell. The app does not start or replace a terminal. It does not change Kelpi's `MainActivity` or S05 wiring.

The pane keeps a separate renderer and input queue for each attachment. Key bytes go to `write`. Renderer replies go to `automaticInput`. A measured layout change updates the local grid and requests PTY resize. An inbound resize updates the renderer without requesting a PTY resize. Detach discards pending output callbacks and closes the viewer, not the terminal.

## Run the replay

Use a Linux x86-64 host with a licensed Android SDK, JDK 17 and 21, Python 3.11 or newer, OpenSSH, ImageMagick (`magick`), and `hc` 0.1.23. The SDK needs Android platform 36, build-tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. The recorded NixOS run used `/tmp/kelpi-s04-origin-probe/sdk`, with repaired NDK and CMake executables. Use that SDK if available or supply a working equivalent.

1. Boot a new API 36 x86-64 emulator with a private AVD directory. Use an AVD name beginning with `s04view` and an unused emulator console port. Start an isolated ADB server on a nondefault port and set that port in the emulator's environment. Use only an emulator you own. The driver refuses a server with another device, an unexpected AVD name, or a preinstalled probe package.
2. Set the paths below. `CONNECTBOT_SOURCE` must contain commit `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`. `HERDR_KT_SOURCE` must contain commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. The Kelpi checkout must contain the merged adapter commit `3c583062176321ad22fd6d9d112edab0d82da070`.
3. Run the script with a new output directory outside the checkout.

```sh
export ANDROID_HOME=/path/to/sdk
export JDK17=/path/to/jdk-17 JDK21=/path/to/jdk-21
export AAPT2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
export CONNECTBOT_SOURCE=/path/to/connectbot-termlib
export HERDR_KT_SOURCE=/path/to/herdr-kt
export ANDROID_ADB_SERVER_PORT=5071 ANDROID_SERIAL=emulator-5582 S04_AVD=s04view
bash docs/evidence/s04-view/run.sh /tmp/s04-view-evidence
```

The script checks the engine patch, the patched Git tree, and the native source tree before building a local AAR. It validates the herdr-kt publication and confirms that the consumer resolves the Android AAR. It copies the adapter source from Git into the temporary consumer. Set `GRADLE_OFFLINE=1` to use cached dependencies for the two builds after the pinned SDK publication is available. The script prints the temporary build directory and leaves it available for inspection. It packages the ConnectBot Apache license and modification notice, the complete libvterm MIT notice, and the herdr-kt license and notice under `assets/notices`. Do not commit either AAR or the APK.

The driver starts a disposable Core and key-only SSH server with private runtime files. ADB reverse exposes only the loopback fixture to the emulator. The driver saves screenshots, the fixture event log, and the framed traffic log to the output directory. It removes the installed APK and the ADB reverse rule when it exits. Do not use the debug app or traffic logger with a production host.

## Interpret the evidence

See the [build and replay record](replay.txt), the [shell screenshot](shell.png), and the [reattached TUI screenshot](reattached-tui.png).

- The driver checks fixture output in the actual Android framebuffer. It checks commands, size changes, and process identity at the host. A local unit test forces a queued and a late callback against a discarded pane and confirms that neither reaches the old writer or the replacement writer.
- Core 0.1.23 sends resize notifications only to observers. The driver checks that a second viewer can resize the live PTY and that an Android terminal reply does not take size leadership. It then injects one inbound `RESIZE` frame in the private relay to test the Android receive branch. The renderer's right-margin report confirms the new grid and the wire log confirms no outbound `RESIZE`. The injected frame is not evidence that an active Core viewer receives resize notifications.
- This probe covers one foreground emulator, a synthetic shell and TUI, and keyboard events sent through Android input. It does not establish physical-device or IME compatibility, exact multi-viewer redraw behavior, Pi dialog support, app-switch survival, or network reconnect. Detach preserves the process, not its previous grid. The input queue test does not enumerate native close races. The [engine probe](../s04/README.md) records those separate tests.
