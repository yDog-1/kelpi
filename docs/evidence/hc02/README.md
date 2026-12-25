# Verify two Pi chats in one Herdr App Space

Use a private Core runtime, a disposable SSH listener with test keys, and a fresh Android emulator. Follow the [test isolation guide](../test-isolation.md) and [SSH host setup](../../../host/README.md). Prepare the [production renderer publication](../s04-view/README.md#opt-in-to-production-packaging), then build the ordinary launcher:

```sh
./gradlew :app:assembleDebug
```

## Prepare the agents

1. Run `python3 docs/evidence/hc02/model.py "$scratch"` on the test host. Use a new scratch directory. Read the loopback port from `$scratch/model-port`.
2. Create two unused Pi agent directories on the host. In each directory, save this `models.json`. Replace `PORT` with the port from the previous step.

   ```json
   {
     "providers": {
       "loopback": {
         "baseUrl": "http://127.0.0.1:PORT/v1",
         "api": "openai-completions",
         "apiKey": "synthetic",
         "models": [{"id": "fixture"}]
       }
     }
   }
   ```

3. Create one Space in Herdr App with a shell terminal. Start two Pi terminals in that Space with different working directories. For each, use a separate `PI_CODING_AGENT_DIR` and launch `pi --offline --no-extensions --provider loopback --model fixture -e /path/to/host/pi/kelpi-bridge.ts`. Check with `herdr-app ls` and `hc get` that the terminals belong to the Space and have separate live Pi processes.

## Check the Android app

1. Connect using the saved test host and open the Space. Select Alpha and send `HC02AlphaPrompt`. Wait for `Alpha first fragment`, then save `HC02AlphaDraft` without sending it. The model emits periodic fragments while it waits for `$scratch/release-alpha`.
2. Select Beta while Alpha still shows **Kelpi: Receiving…** in the terminal list. Send `HC02BetaPrompt`. Wait for `Beta final response` and save `HC02BetaDraft` without sending it. Confirm Alpha still shows **Kelpi: Receiving…** before you create `$scratch/release-alpha`. The test must finish this step within four minutes of the first model request.
3. Create `$scratch/release-alpha` and select Alpha. Verify that Alpha shows `Alpha final response` and `HC02AlphaDraft`, with neither Beta's response nor its draft. Switch back and check that Beta still shows `Beta final response` and `HC02BetaDraft`.
4. Select the shell. Check that it has no message field or **Send** button. Tap **Open terminal** and check that it opens the shell terminal.
5. Check that `$scratch/requests.jsonl` contains one request with `HC02AlphaPrompt` and one with `HC02BetaPrompt`. Neither request should include the other prompt or an unsent draft. End the test and remove the disposable credentials and runtime.

## Result

The renderer-enabled debug APK had SHA-256 `01190666033b73a911513e1320627227d32394ebdfd1697d6e7e7d5494a69073`. The run used an Android 16 API 36 x86_64 emulator, Herdr App 0.1.21, Core 0.1.23, OpenSSH 10.6p2, herdr-kt 0.3.0, and Pi 1.10.0.

- Beta finished while Alpha was still running. With Beta selected, the Space list showed Alpha receiving and Beta finished. Core independently reported Alpha as `working` and Beta as `done` before the model released Alpha.
- Switching between the two chats kept the completed responses and unsent drafts separate. The model received exactly one request per agent, without the other agent's prompt or either unsent draft.
- The shell offered **Open terminal** and no composer. Its terminal displayed new output sent through a separate Core client. The shell surfaced the missing Pi extension explanation rather than the generic terminal-only message.
- The test stopped the private emulator, SSH listener, and Core. It removed the disposable credentials and verified the two Pi processes and bridge sockets were gone.

In this run, the list status described prompts sent from Kelpi, not agent work started through another client. The [external work follow-up](external-working.md) separately checked an externally started held turn on API 36. An earlier run paused Alpha without sending any fragments and hit the existing 30-second bridge idle timeout. The final model fixture sends periodic fragments; this test does not establish recovery from a long silence. It does not cover physical Android hardware, push delivery, or a layout write from Kelpi.
