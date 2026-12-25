# Preserve a completed Pi reply across SSH reconnect

This check covers [Kelpi #121](https://github.com/yDog-1/kelpi/issues/121), not the full R01 release gate. It uses the ordinary debug launcher without the terminal renderer, a disposable OpenSSH guest with Core 0.1.23 and Pi 1.10.0, and a private Android 16 API 36 emulator with image build `BE2A.250530.026.D1`. Use the [test isolation guide](../test-isolation.md).

## Run the regression

[Kelpi #123](https://github.com/yDog-1/kelpi/issues/123) covers the hidden flow. The optional review control verifies that Kelpi can display the reply before the cut.

Use the [W01 prerequisites and nine local `W01_*` exports](../w01/stale-send/README.md#replay). Run only the export lines from its setup block, not its stale-send command. From the repository root, build the ordinary APK with all opt-ins off. Record the source revision and SHA-256. The digest checks the file copied to scratch, not its provenance.

```bash
nix develop --offline --command ./gradlew --offline :app:assembleDebug
apk=app/build/outputs/apk/debug/app-debug.apk
git rev-parse HEAD
sha256sum "$apk"
export W01_APK_SHA256=$(sha256sum "$apk" | cut -d' ' -f1)
replay=docs/evidence/w01/stale-send/replay.sh
nix develop --offline --command bash "$replay" "$apk" hidden
```

For the pre-cut control, replace `hidden` with `review`. Omitting the mode runs W01, not this test. To check the regression, keep the replay checkout and substitute the archived baseline APK path and its known digest below. Run one replay at a time with a fresh lease. During concurrent runs, some attempts recorded no prompt after Send. The replay stops before cutting SSH in that case.

The W01 launcher creates a private ADB server, emulator, network and guest. Only the Android reverse mapping goes through the [TCP relay](reconnect/relay.py). The provisioning connection goes directly to the guest. The [scenario](reconnect/scenario.sh) presses Home as soon as the loopback model records the request. It releases the blocked response only after Kelpi reports that its activity is hidden. The guest records the authenticated Android SSH connection for Core without delaying or rewriting Core messages. The [UI check](reconnect/review.py) reads the selected terminal, status and exact answer from one Android accessibility snapshot.

Save stdout and stderr together. The replay prints the APK digest, selected UI labels, connection log, Pi identity and receipt counts. Do not retain raw UI dumps, serial output or key files. Require both `NAMESPACE CLEANUP PASS` and `SCRATCH CLEANUP PASS`, even on failure.

- Exit 0 and `PRODUCT PASS`: the exact finished answer is visible on the same live Pi. The model and Pi each recorded the marker once.
- Exit 42 and `PRODUCT FAIL`: the same terminal is connected and shows **Ready to send** without the exact reply after reconnect. Check the host counts and UI labels.
- `PRODUCT NOT VERIFIED` or missing evidence: diagnose the failed step. A missing status, a still-processing reply or a setup failure is not a reproduction. Treat missing or failed cleanup separately.

Run the classification controls without an emulator: `python3 -B -m unittest discover -s docs/evidence/r01/reconnect`.

## Packaged replay results

| Ordinary debug APK | `hidden` | `review` |
| --- | --- | --- |
| Archived `cc87024` (digest below) | 42, **Ready to send** without the reply | 42, reply visible before the cut and missing afterward |
| Merged `b730a81`, SHA-256 `a62008ef4b1beb8ee1772621f61ca05a42f3c57746a3232017471c4c46a1e51c` | 0, exact finished reply | 0, same finished reply before and after the cut |

In all four runs, the original Pi stayed live, the model and Pi each recorded the prompt once, and both cleanup checks passed. Earlier attempts that stopped during setup or recorded no prompt did not exercise recovery. Check the exact Port value and host fingerprint before connecting. After dismissing the keyboard, wait for stable Send bounds. Never tap Send again to recover a failed run.

## Original #121 observations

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

Each run used its own guest, emulator, SSH key, and Pi session. Cleanup left no private namespace processes or TCP listeners and removed the owned scratch directory. The fixed app still labels response completeness as unknown. The run does not cover a replaced client process, a physical device, or reconnect before handling the sent draft.
