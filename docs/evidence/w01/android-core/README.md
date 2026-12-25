# List one live Core terminal from ordinary Kelpi

This is the Android connection check for W01. It uses one disposable Core shell. It does not test Space membership, Pi, terminal rendering, or a physical device.

## Replay

Use an x86_64 Linux host with KVM, unprivileged user, mount, network, and PID namespaces, Nix, OpenSSH client tools, `ip`, `ss`, and Python 3. Review the [Android SDK terms](https://developer.android.com/studio/terms). Follow the [test isolation guide](../../test-isolation.md). Do not use an existing AVD, ADB server, or SSH credential.

Supply these local inputs. If any are missing, obtain the pinned Nixpkgs source, Core package and closure, and the Android SDK tools and system image from your trusted sources before starting. Realize the NixOS VM build dependencies for that Nixpkgs snapshot in the local store first. This run needed no input fetches: Nix built only the guest derivations that used the fresh public provisioning key. The replay disables Nix substitutes and remote builders and bounds the Nix invocation to four minutes. These settings do not give the host Nix daemon a private network namespace.

| Variable or argument | Input |
| --- | --- |
| `W01_NIXPKGS` | Nixpkgs source in the Nix store. The run used `/nix/store/k4kd569zprh4iiyhjdj9dr75q4c76nia-agx186f1zsr1bwdq57bf1mcz1x4nr7x7-source`. |
| `W01_CORE` | Pinned Core 0.1.23 package in the Nix store. The run used `/nix/store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23`. |
| `ANDROID_HOME` | SDK directory containing `platform-tools/adb`. The run used ADB 37.0.1. |
| `W01_EMULATOR` | Emulator executable. The run used emulator 37.3.9. |
| `W01_IMAGE` | Directory containing the API 36 default x86_64 system image. The run used build `BE2A.250530.026.D1`. |
| `app-debug.apk` | Local ordinary debug APK. The default expected SHA-256 is `e3fcfc1c046c42df9ef1e9dcf31d57a32bdb09baeead0df44c5faea531dcd748`. |

### Choose the APK

For the exact replay, obtain a copy of the original local APK from the test operator and compare its `sha256sum` output to the default above. In this run it was supplied at `/tmp/kelpi-roadmap-sync.1Vz6M0/app/build/outputs/apk/debug/app-debug.apk`. That is a local path, not a download location. The supplying checkout was clean at `09fe418`, whose diff from `9310cd2` changes only documentation. The digest identifies the supplied bytes. It does not prove a source-to-binary match. This was not a rebuild or a release APK.

To test a fresh local build instead, use a clean checkout of `9310cd2` and build the ordinary debug variant. These flags apply to that historical checkout; current builds require the [production renderer publication](../../s04-view/README.md#opt-in-to-production-packaging) and do not allow `-PkelpiProductionTerminal=false` for the ordinary debug variant:

```sh
./gradlew -PkelpiFixture=false -PkelpiTerminal=false -PkelpiS05=false \
  -PkelpiS06=false -PkelpiProductionTerminal=false :app:assembleDebug
apk=app/build/outputs/apk/debug/app-debug.apk
python3 -B docs/evidence/r01/check-apk.py \
  --aapt2 "$ANDROID_HOME/build-tools/36.0.0/aapt2" "$apk"
sha256sum "$apk"
```

Prepare Gradle dependencies before the isolated run. Debug signing and build inputs can change the digest. For a different APK, set `W01_APK_SHA256` to its recorded digest and report that run as a separate artifact result. Do not treat its self-computed digest as independent provenance.

### Run the check

```sh
bash docs/evidence/w01/android-core/replay.sh /path/to/app-debug.apk
```

The replay takes these steps:

1. Create exclusive scratch under the caller's home, outside `/tmp`. Verify the private user, mount, network, and PID namespace IDs, PID 1, and the fresh procfs before enabling cleanup. Mount and verify a private `/tmp` so emulator crash files cannot reach the host's `/tmp`. Boot a fresh NixOS guest and headless Android AVD with only loopback and no routes. Verify that the private ADB listener belongs to the launched server and require the expected AVD and serial. See the [N02 AVD recipe](../../n02/README.md#private-replay).
2. Read the guest RSA host public key from the owned VM serial console. Use that key for strict provisioning SSH. Start one live shell as `w01`, the guest's dedicated nonroot user. Use the same default Core endpoint for provisioning and Kelpi.
3. Map Android `127.0.0.1:22222` to the guest SSH forward with the private ADB server. Require no existing Kelpi package and install the ordinary APK without replacement. Launch it. Drive setup with UIAutomator dumps and `adb shell input`. Compare the displayed host fingerprint against the serial-derived fingerprint before confirming it. Generate an RSA client key in Kelpi and register only that public key in the guest's `authorized_keys`.
4. Tap **Save & Connect**. Require **Connected**, **Select a session**, and exactly the terminal address reported by Core. Match guest SSH authentication to the generated client key. Check that Core still reports that terminal as live.
5. Report the product result separately from cleanup. Disconnect, uninstall Kelpi, and stop Core. Remove the ADB reverse mapping. Shut down the emulator and VM through their own control interfaces. Signal only the replay's tracked shell jobs if needed. Check that no processes or TCP listeners remain in the private namespace. If this check fails, report a cleanup failure and let Linux terminate the remaining namespace processes on PID 1 exit. Delete only the owned scratch, including the AVD, guest disk, disposable keys, and raw output. Nix build outputs can remain in the store. Only the public provisioning key enters the guest build.

To check that invalid inner entry refuses without attempting any mutation, run:

```sh
bash docs/evidence/w01/android-core/test-inner-entry.sh
```

## Result

**Artifact.** The supplied APK matched the default digest and passed the [ordinary APK inspection](../../r01/APK-CHECK.md). The manifest identified `jp.ydog.kelpi` version `0.3.0` (code `3`) and launcher `jp.ydog.kelpi.MainActivity`.

**Product.** The ordinary launcher listed `t1` under **Select a session** on the fresh API 36 emulator. The guest ran Core 0.1.23 and OpenSSH 10.6p2. Core reported `t1` as the single live terminal named `w01-android-live`. The guest accepted the Kelpi-generated RSA client key for `w01`. The run kept strict host-key checking enabled and did not exercise wrong-pin rejection.

**Cleanup.** The replay exited `0`. Android disconnected, the package was uninstalled, and Core reported that it stopped. No processes or TCP listeners remained in the private namespace before PID 1 exited. The owned scratch was removed. The caller's `/tmp` retained the same device and inode before and after the replay.

**Entry guards.** The bounded control rejected direct inner entry, PID 1 with inherited procfs, and entry without caller namespace IDs. None attempted a mutating command.
