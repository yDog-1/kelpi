# Prove the one-host monitoring adapter

[Kelpi #163](https://github.com/yDog-1/kelpi/issues/163) has two validation paths: a standalone JVM protocol proof and the app's monitoring adapter. Ordinary builds use Maven Central `herdr-kt-android:0.4.0` and `HerdrAppLayout.watch`.

## Test the Android integration

Use JDK 17 and Android SDK 36. Run from the Kelpi root with a private Gradle home. Build and test against the published AAR:

```sh
scratch=$(mktemp -d)
export GRADLE_USER_HOME="$scratch/gradle"
./gradlew -PkelpiJvmOnly=true :app:verifyAndroidArtifact :app:testJvmUnitTest
```

The renderer-free lane uses the `jvm` Android build type. It does not enable a release variant. Use the development shell's AAPT2 override on NixOS.

Run the app smoke against the official archive described below. The runner resolves the published SDK and runs the app test against disposable Core. It fails if the smoke test is skipped. The runner rejects `kelpiWatchSdkRepo` in Gradle arguments and the `ORG_GRADLE_PROJECT_kelpiWatchSdkRepo` environment variable. Ensure Gradle properties and init scripts do not set it indirectly. On NixOS, pass the AAPT2 override as a Gradle argument because the namespace clears `GRADLE_OPTS`.

To test the runner's property preflight without Gradle or Core, run `python3 docs/evidence/163/test-app-smoke-preflight.py`.

```sh
bash docs/evidence/163/run-app-core-smoke.sh \
    /path/to/herdr-core-linux-x86_64.tar.gz
```

The watcher owns list and layout. The chat screen labels an unverified list and keeps the last successful rows on transient failure. A subscription-only failure retries on the same Core session with bounded backoff. Reconnect starts a new watcher. Pi discovery and positive Working samples run periodically while inventory is current. A scoped send still requires fresh Core identity and pane membership. A list or layout change during admission can reject a scoped send without dispatch.

The pinned SDK refreshes the two sources in one worker. A slow document read can delay an already queued inventory refresh until the read finishes or times out. The UI reports the latest emitted observation, not a guarantee that the worker has no pending reads. The smoke uses the Android app's session code on the JVM, not a phone, live Pi, or an SSH transport. App fixtures cover reply and draft isolation across replacement.

## Verify actual terminal removal in the ordinary APK

Run the [isolated Android replay](../android-replay/README.md) with a trusted renderer-enabled debug APK. Use the exact source commit or a `main` commit with the same Git tree so the replay can load the matching Pi bridge. From the repository root, with the replay inputs available:

```sh
bash docs/evidence/170/replacement/run.sh --terminal-removal \
    /path/to/app-debug.apk "$apk_sha256" "$source_commit"
```

The replay uses two real Pi sessions in one disposable Core Space. It saves a draft in Beta without sending, then confirms both terminal rows in **All terminals** and **W01-Alpha**. From outside the app it runs `hc kill` and `hc rm` on Alpha's actual terminal. Separate `terminal.list` reads check that Alpha is absent from both live inventory and the full record list, while Beta is still live. Without restarting the app, the replay requires current inventory and Beta's row in both views, with Alpha absent. Opening Beta from Inbox must restore its exact unsent draft. Core and the Pi bridge verify Beta's terminal, process and session identity, and its session journal must be unchanged. The loopback model must receive zero requests.

### Recorded result

- **APK:** ordinary renderer-enabled Kelpi `0.3.0` (3), [PR #212 CI artifact](https://github.com/yDog-1/kelpi/actions/runs/52304526366/artifacts/18054301517), SHA-256 `8021b8212af02a95696b3d8907f6d4a9ccaa4e3203456fb66720fc37a90e57c1`. CI built `ac0dba102ec4da1a0724b608d22c08d340441265`, whose Git tree `1bd578fad6fd119cfa482ace9656eb716a8a7db2` matches `main` at `fcae6477a01f56882bcb726b59837c121fa1301e` exactly.
- **Environment:** Android 16 (API 36), x86_64 Google APIs image `BE2A.250530.026.F3`, Android Emulator `37.3.9.0`. Published herdr-kt `0.4.0`; disposable OpenSSH guest with Core `0.1.23`, Herdr App `0.1.21`, and Pi `1.10.0`. Used the local Nix replay inputs with the Google APIs image rather than the default system image.
- **Product pass:** Alpha (`t2`) disappeared from the independent Core reads and both app views. Beta (`t3`) remained visible, retained the exact editable draft, and kept the same Core and Pi identities and session journal. No Send was tapped and the loopback model received zero requests.
- **Cleanup pass:** Replay exited `0`. It removed the APK and reverse mapping, shut down the disposable guest and emulator, verified no remaining namespace processes or TCP listeners, and removed runtime scratch and test credentials.

This does not repeat same-terminal Pi replacement, inject a list error, or validate physical-device SSH continuity or IME behavior.

## Build and test the proof

Use JDK 17 and a local herdr-kt Git repository with commit `87a2567ef4a5d2d657e18ce4c573961aae09b06b`, the merge of [herdr-kt #223](https://github.com/yDog-1/herdr-kt/pull/223). Run from the Kelpi root. Use a private Gradle home, not an active project's cache. The wrapper and dependencies need network access on the first run unless you supply a populated read-only dependency cache.

```sh
proof="$PWD/docs/evidence/163/monitoring-proof"
scratch=$(mktemp -d)
export GRADLE_USER_HOME="$scratch/gradle"
bash "$proof/prepare-bundle.sh" /path/to/herdr-kt "$scratch/bundle"
manifest_sha=$(sha256sum "$scratch/bundle/manifest.json" | cut -d ' ' -f 1)
./gradlew -p "$proof" --no-daemon \
    -PmonitoringBundle="$scratch/bundle" \
    -PmonitoringManifestSha256="$manifest_sha" \
    test
```

The producer exports the exact Git tree and uses the [upstream local-bundle procedure](https://github.com/yDog-1/herdr-kt/blob/87a2567ef4a5d2d657e18ce4c573961aae09b06b/scripts/release/consumer/README.md#local-preview-bundle). It publishes only to a local directory, under `0.0.0-kelpi163.87a2567e`. Record the manifest digest printed by the producer. The digest binds the consumer to that bundle; it is not a signature or a cross-build reproducibility claim. The consumer checks every bundle file and resolves the SDK group exclusively from that directory. `verifySdk` checks that runtime and fixture both use the pinned JVM JAR. Neither the app nor `mavenLocal()` participates.

`test` runs the real public `HerdrAppLayout.watch` over a scripted framed peer. The tests cover independent list and document outcomes, initial failure versus empty inventory, live-only placement, retained stale reads, successful null and label fallback, in-flight invalidation, heartbeats, `missed`, and replacement while an old read is pending. The replacement test withholds the old subscription's CLOSE acknowledgment and checks that the owner already sees the retained rows as stale. The old caller-owned session still serves an unrelated RPC after retirement. See `monitoring-proof/build/test-results/test/` for the test report.

The [pinned Core frame contract](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#L47-L63) uses kind `2` for CLOSE on the channel that ends and keeps JSON-RPC on channel `0`. The [pinned SDK watcher](https://github.com/yDog-1/herdr-kt/blob/87a2567ef4a5d2d657e18ce4c573961aae09b06b/docs/herdr-app-layout.md#watch-the-local-inventory-and-layout) reports a subscription-only CLOSE as `SubscriptionEndedException`, not session loss. The fixture sends a CLOSE with a synthetic JSON reason on the channel returned by `events.subscribe`. It does not send EOF or answer a client detach. The adapter marks the retained snapshot `UNAVAILABLE` and not current. A typed `server.status` request then succeeds on channel `0` of the same session.

## Run the disposable Core smoke

Run on Linux x86-64 with user, network, PID, and mount namespaces and Python 3 with `pidfd_open`. Acquire the [official Core v0.1.23 archive](https://releases.herdr.dev/core/0.1.23/herdr-core-linux-x86_64.tar.gz) separately. The source pin is `d21484342a1431b018f41e753b328ad049983649`. The runner verifies the archive SHA-256 and extracts the executable into private scratch. It never looks up `hc` on `PATH`.

```sh
bash "$proof/run-core-smoke.sh" "$scratch/bundle" "$manifest_sha" \
    /path/to/herdr-core-linux-x86_64.tar.gz
```

The helper reruns `test` and stages `installDist` in a new private directory. It runs only that distribution. It starts Core in a fresh network namespace with no external interfaces, clears inherited environment variables, and assigns a unique `HC_SESSION` with private HOME and XDG directories. The socket is under the private runtime directory.

A separate control session changes synthetic terminals and the document. The observer checks fresh inventory, label placement, a pane move, finish, and new inventory and layout after reconnect. The control session alone checks `terminal.rm`: the observer already filtered the finished record out. The scripted fixture proves authoritative omission at the adapter output. The control session also checks that observation leaves the document value and version unchanged.

The helper checks that `server start` and `server status` report the same owned PID. It holds that process's pidfd, requires `server stop` to return `stopped: true`, and waits for the PID to exit. The stop runs after a failed smoke too. A deadline bounds the namespace lifetime, and the helper removes its scratch directory. Exit `77` means a namespace or pidfd prerequisite is unavailable. Do not substitute a shared runtime or an SSH host.

## Local result

The pinned JVM build passed all six fixture tests with no skips. The bundle manifest for the replay had SHA-256 `efe604c1474fc2d1757ae9a1bef06087ff10722f8939769b60ebaa2e36895398`. The consumer rejected a wrong manifest digest before building. Removing the live filter in a scratch copy failed the inventory assertion: expected `[t1]`, got `[t1, t2]`.

For [the subscription-close review](https://github.com/yDog-1/kelpi/pull/183#discussion_r5054750982), `coreClosingOnlyTheEventChannelLeavesTheSnapshotAndRpcSessionUsable` passed against the pinned JVM JAR. Forcing the adapter to report `DISCONNECTED` in a scratch copy failed at `expected:<UNAVAILABLE> but was:<DISCONNECTED>`.

The isolated Core smoke passed against the checksum-verified v0.1.23 archive. It checks whole-session loss, not the scripted subscription-only CLOSE. The replacement observer saw the terminal and document created in the gap. The control checks confirmed removal and the unchanged document. In a separate scratch copy, reversing the post-removal assertion made the live smoke exit 1 with `negative control: expected the removed record to remain`. Both runs confirmed `stopped: true` and observed their owned PID exit. Both unique stage directories were removed.

## Preserve these invariants when wiring the app

- Collect `monitorInventory` once per connection owner. Set the owner's active session to null on loss or to the replacement **before** submitting it. Publish the view through `InventoryObservation.forOwner(activeSession)` whenever the owner changes or an observation arrives. A snapshot tagged with a different session retains its rows but is not current, even while the old watcher waits for CLOSE. The owner must also retire pending Pi probes. The watcher does not own the session or the reconnect policy.
- Keep last-good rows on a failed list and surface their stale or unknown freshness. Remove rows on successful omission or finish. Retain a failed document's last good value and re-resolve it against the latest live inventory. Treat successful null as absence, not an RPC failure. `current` means both reads succeeded on a watching feed. It does not promise atomic membership.
- Keep a separate status sample and Pi discovery path. The watcher does not invalidate on status or foreground changes. Kelpi clears the positive Working badge on a failed list and publishes inventory freshness. Do not turn missing Working evidence into Idle or Done.
- Preserve the existing Pi identity, run recovery, and draft keys. Runs use terminal, process PID and start ticks, and Pi session identity. Drafts use saved host and Pi session. A reused terminal address is not the same agent. Keep branch checks and do not replay prompts on reconnect.
- Keep scoped send admission independent of monitor output. Re-read live identity and supported document pane membership before sending. Do not authorize from labels or cached reads. Keep the draft when the gate rejects the send.

The proof does not exercise Pi, drafts, send admission, Android, SSH, ADB, the desktop app, or shared hosts. Scripted RPC failures do not establish that the live smoke encountered an RPC failure.
