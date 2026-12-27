# Native Inbox fixture

For the ordinary APK and live same-terminal Pi replacement, see the [replacement replay and result](replacement/README.md).
For live status, exact-agent draft recovery, and the four ordinary APK results, see the [live Inbox replay](status.md).

Build the fixture with `./gradlew -PkelpiFixture=true :app:assembleFixture`. Install `app/build/outputs/apk/fixture/app-fixture.apk` on a disposable emulator. Open **Kelpi Inbox Fixture** from the Android launcher.

For the automated replay, use a clean private API 36 emulator with a tall portrait screen. The replay checks all six rows together at 1080 × 2400 pixels and 420 dpi. Follow the [fixture isolation setup](../d01/README.md#replay-on-a-disposable-avd) for the private ADB server. Leave the fixture uninstalled before running this command from the repository root:

```sh
python3 docs/evidence/170/inbox-smoke.py "$ADB" "$ANDROID_ADB_SERVER_PORT" "$ANDROID_SERIAL" "$D01_AVD"
```

Run the replay without `-O` or `PYTHONOPTIMIZE`. To check that both settings are rejected before ADB runs, use `python3 docs/evidence/170/test-inbox-smoke.py`. This check does not need an emulator.

The replay opens the launcher entry, checks the priority groups and their row labels, and omits then restores Cedar. Cedar disappears while Birch remains the only Done agent. The replay opens the existing fake chat destinations and checks that Atlas and Birch retain separate drafts after returning through the Inbox. It also opens Fjord even though its last status is stale. The test removes the APK it installed.

The fixture uses the app's existing chat UI and in-memory draft controller. It has no host connection. Fixture drafts survive navigation, not a restart. The observations are synthetic; the test does not establish live status mapping, freshness, or persistence. Live inventory and ordinary launcher wiring are separate from this fixture. See [#163](https://github.com/yDog-1/kelpi/issues/163).
