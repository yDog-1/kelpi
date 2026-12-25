# Preserve a completed Pi reply across SSH reconnect

This check covers [Kelpi #121](https://github.com/yDog-1/kelpi/issues/121), not the full R01 release gate. It uses the ordinary debug launcher without the terminal renderer, a disposable OpenSSH guest with Core 0.1.23 and Pi 1.10.0, and a private Android 16 API 36 emulator with image build `BE2A.250530.026.D1`. Use the [test isolation guide](../test-isolation.md).

1. Open the live Pi chat in Kelpi. Send a uniquely marked prompt. Withhold the loopback model's reply until the app has gone into the background.
2. Release the reply. Confirm the matching assistant reply and its stop reason in the Pi session before interrupting the app's only SSH transport. Leave the guest, Core, and Pi running.
3. Observe a new authenticated SSH connection before returning to the app. Verify the same Pi address, PID, and process start ticks. Look for the matching answer in the chat without using Send or the manual reconnect action.
4. Confirm that the model and the Pi session each recorded the prompt exactly once. Remove the guest, AVD, credentials, and private network.

| Ordinary debug APK | Result |
| --- | --- |
| Baseline `cc87024`, SHA-256 `116443b62457a2eaadaf5d4b7aba5c9824b79311f6286e5eb825915b3e5e3a7e` | Pi finished and received one prompt. Kelpi reconnected but showed **Ready to send** without the completed reply. |
| Fix `e1fe023f5b5a03e26474fcbe1fb82fa3ae29c89b`, SHA-256 `56374c0b4952785d73d1c276df2011f28af4bf6b497012d74131ec82ab90cade` | Kelpi reconnected and displayed the exact reply under **Response finished**. Pi and the model still recorded one prompt each. |

## Control: reply visible before the SSH cut

Repeat the check with both APKs. Before interrupting SSH, bring Kelpi forward and require the original Pi selection, exact reply, and **Response finished** together. Return to Android Home and require a fresh hidden event before cutting SSH. The baseline lost the rendered reply after reconnect. The fix showed the same reply after reconnect without another send. In both control runs, the original Pi remained live and Pi and the model recorded one prompt each.

Each run used its own guest, emulator, SSH key, and Pi session. Cleanup left no private namespace processes or TCP listeners and removed the owned scratch directory. The fixed app still labels response completeness as unknown. The run does not cover a replaced client process, a physical device, or reconnect before handling the sent draft. [Kelpi #123](https://github.com/yDog-1/kelpi/issues/123) tracks delivery of the reusable Android replay separately.
