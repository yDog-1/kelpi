# Inbox pin and read-state fixture

Kelpi marks an agent unread when it observes a transition from a known Pi activity to **Done** or **Needs you**. A first sample, an unknown or stale interval, or reconnect establishes a new baseline, not an unread event. Kelpi does not recover attention events missed during a gap. **Mark read** clears the badge without changing the activity label. Removed agents disappear from the list, and a different Pi at the same address starts with clean flags. Local flags are keyed by saved host and exact Pi identity; no chat content is stored.

## Replay

Build `./gradlew -PkelpiFixture=true :app:assembleFixture` and install `app/build/outputs/apk/fixture/app-fixture.apk` on a clean, isolated API 36 emulator attached to a private ADB server. The checker expects a fresh installation of `jp.ydog.kelpi.fixture`, with the device unlocked. Run it from the repository root using the private server port:

```sh
python3 -B docs/evidence/171/check-fixture.py --port 5171 --serial emulator-5554
```

The checker drives the actual Compose Inbox controls using two synthetic agents named **Agent**, distinguished by the status on their rows. It exercises pin, unpin, mark read on one row, rename, simulated reconnect with unknown activity, removal, and replacement at the same address. It then force-stops and reopens the fixture to check that the original agent identities still have their own saved flags.

## Result

Pass on an isolated Android 16 API 36 x86_64 emulator (`BE2A.250530.026.F3`). Fixture APK SHA-256: `36ccff0fe6258f2b87b6412ab47daab5bb73271b78b9a352cd37c02941d6c6ad`. This verifies the Inbox UI and Android metadata store against synthetic snapshots. It does not verify live SSH reconnect, the ordinary APK replacement replay, or a physical device.
