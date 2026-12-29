# Inbox pin and read-state fixture

Kelpi marks an agent unread when it observes a transition from a known Pi activity to **Done** or **Needs you**. A first sample, an unknown or stale interval, or reconnect establishes a new baseline, not an unread event. Kelpi does not recover attention events missed during a gap. **Mark read** clears the badge without changing the activity label. Removed agents disappear from the list, and a different Pi at the same address starts with clean flags. Local flags are keyed by saved host and exact Pi identity; no chat content is stored.

## Replay

Build `./gradlew -PkelpiFixture=true :app:assembleFixture` and install `app/build/outputs/apk/fixture/app-fixture.apk` on a clean, isolated API 36 emulator attached to a private ADB server. The checker expects a fresh installation of `jp.ydog.kelpi.fixture`, with the device unlocked. Run it from the repository root using the private server port:

```sh
python3 -B docs/evidence/171/check-fixture.py --port 5171 --serial emulator-5554
```

The checker drives the actual Compose Inbox controls using two synthetic agents named **Agent**, distinguished by the status on their rows. It exercises pin, unpin, mark read on one row, rename, simulated reconnect with unknown activity, removal, and replacement at the same address. It then force-stops and reopens the fixture to check that the original agent identities still have their own saved flags.

## Result

Pass on an isolated Android 16 API 36 x86_64 emulator (`BE2A.250530.026.F3`). Fixture APK SHA-256: `36ccff0fe6258f2b87b6412ab47daab5bb73271b78b9a352cd37c02941d6c6ad`. This verifies the Inbox UI and Android metadata store against synthetic snapshots; reconnect is simulated.

## Ordinary APK over isolated SSH

Both the [standard `inbox` replay and its `inbox-metadata` variant](../android-replay/README.md) passed against the [ordinary PR #217 debug APK](https://github.com/yDog-1/kelpi/actions/runs/52408212004/artifacts/18098225477), built from merge checkout `03c0731c99d8b1de8943256ba770baef0c9cfc66` (PR head `54bceb512385115cd1afc1cdcff69d311a37094e` on `259432a278170086a00decda73afb92b81562264`). APK SHA-256: `646075c0e53ed778761ccc156cad4a566fb532c9a65af5e739ff93b3141519cc`.

- **Environment:** Isolated Android 16 API 36 Google APIs x86_64 image (`BE2A.250530.026.F3`), emulator `37.3.9.0`, herdr-kt `0.4.0`, Core `0.1.23`, Herdr App `0.1.21`, Pi `1.10.0`. The runner used its `W01_SDK` and `W01_IMAGE` overrides for the local SDK and Google APIs image.
- **Metadata replay:** Pinning Alpha moved it to **Pinned**. A real Pi confirmation made it **Unread** without marking Beta unread. Dismissing the confirmation left Alpha unread. After Alpha's Pi exited, its old chat became unavailable, and the Inbox had only Beta with no **Pinned** section or **Unread** badge. A different Pi started in the same shell and terminal address. Its row was unpinned and read. The Inbox stayed on the list until an explicit tap opened the replacement with an empty composer. Independent host checks confirmed changed Pi identity, unchanged terminal and shell identity, and no session-history writes or model requests.
- **Standard replay:** With the old route left open through replacement, it stayed unavailable without a composer or Send. The replacement opened only after returning to the Inbox and explicitly tapping its row.
- **Teardown and limits:** Both replays exited `0` with namespace and scratch cleanup passing. Neither replay forced a live network reconnect or used a physical device.
