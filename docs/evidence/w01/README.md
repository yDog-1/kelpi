# Verify shared Space browsing

Use a fresh Android emulator and a private host runtime. Follow the [test isolation guide](../test-isolation.md) and the [SSH host setup](../../../host/README.md). Use only disposable credentials. The ordinary debug build is sufficient.

For the separate connection check, [list one live Core terminal from ordinary Kelpi](android-core/README.md). That check does not test Space browsing.

1. Open Herdr App against the private Core instance. Create two named Spaces and start one terminal in each. Start a third terminal with `hc run --bg sh`, without a Space label. Record the terminal addresses from `herdr-app ls` and `hc ls`.
2. Connect Kelpi through the saved SSH host. Confirm **All terminals** includes the three addresses. Switch to each desktop-created Space and confirm that the other Space's terminal is absent. Use **Unplaced** to open the unlabelled terminal in the list.
3. Select the first terminal in its Space. If that Space has only one tab, create another tab in Herdr App first. Run `herdr-app do terminal.park --terminal ADDRESS`. Verify that the next Kelpi refresh removes the parked terminal from that Space and clears the selection. Use `hc ls` to confirm the terminal is still live.
4. Read `doc.get` for `herdr-app` before and after browsing. Check both the revision and value. Browsing must not change either.

## Result

Android 16 API 36 x86_64 emulator, Herdr App 0.1.21, Core 0.1.23, OpenSSH 10.6p2, and herdr-kt 0.3.0. The ordinary debug APK had SHA-256 `9a4da340299d6d91b8ea08c779245c87cff2989c525e4393a8e4d492be8b987b`. It selected the correct terminal in both desktop-created Spaces. It listed the plain `hc run` terminal under **Unplaced**. Browsing left the shared document value and revision unchanged. Parking the selected terminal in Herdr App cleared the selection after refresh, and Core still listed the terminal as live. The emulator, desktop instance, SSH listener, and private Core runtime were stopped. Test credentials were removed.

The session-controller tests cover a stale selection when the Pi process at the same address changes. This device check used shell terminals, not live Pi prompts or a physical Android device. It does not establish layout write interoperability.
