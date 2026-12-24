# Verify the keyboard layout

Use the [renderer-enabled debug build](../s04-view/README.md#opt-in-to-production-packaging) and a [disposable SSH and Core host](../r01/relay-free-pi.md). Start one Pi session with the Kelpi extension and one shell terminal. Run the checks in portrait and landscape. Use a docked software keyboard.

1. Open the Pi chat. Enter a draft longer than three lines. Check that the active line and **Send** stay above the keyboard. Scroll a long response without moving the composer or **Send**.
2. Convert text with a Japanese keyboard and confirm the conversion. Check that the confirmed text stays in the draft. Press Return again and check that it adds a newline. Tap **Send** and check that the host receives one message with the converted text and the newline.
3. Open the shell terminal. Run `stty size`, tap **Keyboard**, then run `stty size` again. Check that the pane, its controls, and the active line are above the keyboard. Dismiss the keyboard with Android Back and check that `stty size` reports the original grid. Watch for a detach or reconnect during either transition.

## API 36 emulator result

The ordinary launcher ran on an Android 16 x86_64 emulator with Gboard 15.1.08, Core 0.1.23, and Pi 1.10.0. The private host used a synthetic model endpoint. The baseline used `9310cd27` and APK SHA-256 `9fe9d8283c8a640cb268108a94851f48e49075a224a2b965994e218bda52d361`. The fix used APK SHA-256 `d83605f8f5b76a2da938359a50f86be849747992b479f27fee055869839ccd93`.

Before changing the layout, `dumpsys window` and UI Automator showed the following in portrait:

- The visible IME started at y=1580 px. Chat's scroll area ended at y=1517 px, leaving another 63 px of navigation-bar padding. The composer was clipped at the scroll boundary and Send was absent from the visible UI.
- The terminal pane still ended at y=2337 px. Its PTY stayed at 29 rows and 49 columns while the keyboard covered the pane.

On the fix, the last line of a seven-line draft and Send were visible with the keyboard open in both orientations. In portrait, the response scrolled independently of Send. Gboard converted `にほん` to `日本`. Confirming the conversion and pressing Return did not submit the draft. Tapping Send produced one model request and a response.

The terminal's last line displayed a marker that redrew at the bottom of the PTY on resize. The marker and terminal controls stayed visible. An independent `TIOCGWINSZ` poll of the same PTY saw these settled values. Neither IME cycle showed a detach or a return to the unattached grid.

| Orientation | Grid with IME hidden | Grid with IME shown | Grid after dismissal |
| --- | --- | --- | --- |
| Portrait | 29 rows, 49 columns | 12 rows, 49 columns | 29 rows, 49 columns |
| Landscape | 11 rows, 109 columns | 2 rows, 109 columns | 11 rows, 109 columns |

## Short portrait window follow-up

On a dedicated API 36 emulator at 420 dpi, set the portrait size to 1080 by 1540 px with `adb shell wm size 1080x1540`. Open Chat with a seven-line draft. Show and dismiss Gboard without rotating. Use `adb shell wm size reset` to restore the display when finished.

With the keyboard open, its top was at y=731 px. The first fix (`6eb7440`) left only 7 px of the Send label visible. The follow-up APK (SHA-256 `bb0e4c8f73b3836b4e5993e50719f3f38783727a5d7b240c9235961a450951a5`) placed the full Send action beside the editor. The active line stayed visible, and Android Back restored the stacked composer without losing editor focus or the draft. With the compact editor open, Gboard Return added a line break, and confirming `日本` did not submit the draft. Dismissing the keyboard preserved the confirmed text. In landscape at 1540 by 1080 px, both controls also cleared the keyboard.

Physical-device verification is pending. ADB reported `no permissions` for the attached USB device. These runs did not cover other keyboards, Android versions, Japanese conversion in landscape, or a height change while Japanese text was still unconfirmed.
