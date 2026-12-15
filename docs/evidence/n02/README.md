# N02 terminal event probe

This evidence-only probe does not connect the terminal to a notification interface or enable notifications. N02 is not complete. The renderer exposes no notification-specific OSC hook, and this probe does not test delivery through an attachment or across reconnects.

## Renderer inspection

The S04 renderer is pinned by `gradle/terminal-renderer.properties` to ConnectBot commit `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`, patched tree `9cf4d2ec32657516dcf74d0ca00b71f3fb17a59f`. Inspection of that tree shows:

- `TerminalEmulatorFactory.create` offers `onBell`, `onClipboardCopy`, and `onProgressChange`, but no public OSC notification callback. Kelpi's `createRenderer` supplies only `onOutput`. It does not subscribe to the bell.
- The internal `onOscSequence` passes commands to `OscParser`. Its OSC 9 handler recognizes progress (`9;4`), not an OSC 9 notification. OSC 8, 52, 133, and 1337 have other purposes. This does not establish that any OSC notification format is supported.
- The patched renderer posts bell and other callbacks to a handler. Closing marks the renderer closed and removes queued callbacks. This source inspection does not prove delivery or deduplication across attachment, reconnection, or replay.

## Observed callbacks

The fixture feeds synthetic bytes directly to the packaged native renderer. It records the public bell, clipboard, and progress callbacks. It does not inspect internal OSC parsing or create Android notifications. Each case waits 250 ms for callbacks before the next case.

On an API 36 x86_64 disposable emulator, two complete runs produced the following trace. The terminal APK SHA-256 was `a7d81d508702f2a56579bc547990fecd6c087c60e646a388c05ed27fa1841e2d`.

| Input | Observed callbacks |
| --- | --- |
| Ordinary text | None |
| One standalone BEL | One bell |
| Two consecutive standalone BEL bytes | Two bells |
| OSC 9 notification candidate, BEL terminated | None |
| OSC 9 notification candidate, ST terminated | None |
| OSC 777 and OSC 99 notification candidates, ST terminated | None for each |
| OSC 0 title, BEL terminated | None |
| OSC 9;4 progress | One progress |
| OSC 8 hyperlink | None |
| Malformed nonnumeric OSC | None |
| CSI color and text | None |
| OSC 9 notification candidate split before its BEL terminator | None for the prefix or suffix |
| Standalone BEL immediately followed by renderer close | None before the 250 ms observation ended |

The BEL used as an OSC terminator did not appear as a bell in these cases. Two bells from two bytes do not establish deduplication behavior. The close case is one scheduling observation, not a guarantee about callbacks already running. The probe does not test SSH, attachment, reconnection, replay, other OSC forms, or delivery to a notification interface.

One intermediate replay stopped before `DONE` and was rejected by the script. Its trace restarted partway through. The cause was not established. A subsequent replay completed and matched the full trace. Both replay scripts stopped their owned emulator and ADB processes and checked their listeners.

The ordinary debug and unsigned release APKs contained neither verifier activity in their manifests or DEX files. The terminal APK contained both. This check covers the APKs built for this run, not every possible build configuration.

## Private replay

Review the [Android SDK terms](https://developer.android.com/studio/terms) before using the SDK. Build the pinned renderer and SDK as described in [S04](../s04-view/README.md). Build all three APKs and the terminal unit tests with JDK 17:

```sh
./gradlew --offline -Pandroid.builder.sdkDownload=false \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2" \
  -PkelpiTerminal=true :app:testTerminalUnitTest :app:assembleTerminal \
  :app:assembleDebug :app:assembleRelease ktlintCheck
```

Obtain an exclusive private emulator lease before running the replay. Set `N02_EMULATOR` to the emulator executable and `N02_SYSTEM_IMAGE` to an API 36 default x86_64 image directory. Set `ANDROID_HOME` to an SDK containing platform-tools and build-tools 36.0.0. Then run:

```sh
docs/evidence/n02/replay.sh /tmp/n02-new-output-directory
```

Run `python3 docs/evidence/n02/test-replay-guards.py` to test failed ADB and listener queries without starting ADB or an emulator. The control uses fake commands and does not replace the private replay.

The script creates a network namespace, private ADB server, and disposable AVD. It requires Linux user and network namespaces, `ip`, `ss`, Python 3, and a new output directory. It checks the APK manifests and DEX files, runs the fixture, compares the full callback trace, uninstalls the verifier, and stops its own processes. It rejects unexpected ADB transports. It does not use the default ADB server, a physical device, or network fixtures. The `N02Probe` log and emulator logs remain in the output directory.
