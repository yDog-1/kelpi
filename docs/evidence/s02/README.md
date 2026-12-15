# Verify S02 against a disposable Pi session

The probe runs Kelpi's `PiSessionClient` with the pinned herdr-kt JVM transport over loopback SSH. It starts an interactive Pi with the S02 fixture extension, a synthetic model, OpenSSH, and herdr-core. A second herdr-core client attaches as an observer. The probe does not use a production host, credentials, model, or session.

## Run the probe

On Linux, use the [development shell and SDK pin procedure](../../../AGENTS.md). Put `herdr-core` 0.1.23, `ssh`, `sshd`, and `ssh-keygen` on `PATH`. The probe checks Pi 1.10.0 at the pinned Nix store path in `probe.py`. The Gradle wrapper and JVM dependencies must be cached because the temporary build runs offline.

```sh
bash docs/evidence/s02/run.sh /path/to/local/herdr-kt
```

The runner validates or publishes the SDK pin. It builds the adapter and S01 contract from the app source in a temporary Gradle project and checks both source hashes after the run. The Python fixture and Pi bridge are derived from [P05](../p05/README.md).

## Reconnect protocol

`prompt-v4` sends version 4, the request ID, a fresh random token, the expected Pi identity, the text, and `priorToken`. The initial prompt uses a null `priorToken`; a continuation uses the token from the preceding verified receipt. The helper and bridge use the authenticated SSH connection and private Unix socket. The bridge compares the expected identity with Pi before dispatch. It submits the text as a displayable Pi custom message, with the token in message details. This uses Pi's `sendMessage` API, not the terminal user-input pipeline. In the probe the model receives the prompt as user content, but Pi stores it as a custom message.

The bridge checks the token at `before_agent_start`. It acknowledges the request only after the matching custom message appears both in the active branch and in Pi's model context. An identical terminal prompt has no token. Competing user input interrupts the tracked run instead of adopting the other response. If the custom message changes or disappears before settlement, the bridge cannot report settled status for it.

`{"op":"status","version":4,"requestId":"…","token":"…"}` requests the settled result. Both the stream and status return the same receipt: `kind` is `settled`, followed by `version`, `requestId`, `token`, `acceptedIdentity`, `settledIdentity`, and `text`. Each identity contains `pid`, Linux `startTicks`, `sessionId`, and `leafId`. The bridge serves status only while Pi is on the leaf it captured at settlement.

The adapter requires one complete receipt. It compares all fields of `acceptedIdentity` with the original selection and compares the stable fields of `settledIdentity` with that same selection. The current leaf may advance as the original run settles. Records use compact JSON lines; a round-trip check rejects duplicate keys instead of applying last-key-wins parsing. Invalid, mismatched, legacy, or missing status leaves the run `Interrupted`. `reconnect` only requests status. It never resubmits the prompt.

## What the probe checks

| Case | Expected result |
| --- | --- |
| Complete | Kelpi receives acceptance and `synthetic ` before the model emits the second fragment, then settles with the full text. |
| Lost acknowledgment | The helper consumes acceptance without forwarding it. Kelpi returns `Unknown`, then retrieves the settled text from the original run. |
| Mid-stream drop | The helper closes after the first fragment. Kelpi preserves that fragment and retrieves the full settled text. |
| Mismatch | Wrong request ID, token, original leaf, PID, start ticks, or session ID cannot settle the run. Legacy, malformed, and duplicate-key replies also fail. Moving the real Pi session off its settled leaf prevents recovery. |
| Same-text input | A terminal client sends the exact same text while the model is paused. Pi runs both prompts, but Kelpi neither settles from the terminal prompt nor replays its own. |
| Mutation | An extra Pi hook replaces the custom message token. The adapter cannot verify acceptance or recover its response. |

The fixture checks that the observer sees the synthetic response in the original Pi process. It also checks the model call count, the Pi session ID and process start ticks, and one token-bearing custom message per valid submission. A duplicate-key prompt request must be rejected before the valid prompt is sent.

## Recorded result

Before the v4 migration, all six cases passed against Pi 1.10.0 and herdr-core 0.1.23 on Linux. The adapter and S01 contract source hashes matched before and after that probe. The app's Kotlin style check, debug unit tests, and debug APK build passed separately. That historical result does not verify v4.

## Limits

This evidence covers one in-memory run in a startup-configured Pi on a loopback host. It does not establish Android runtime behavior, production routing or authorization, or recovery across Pi restarts. The fixture trusts the host, the helper, and code loaded into the Pi process. The token correlates a run across authenticated SSH connections; it does not isolate untrusted extensions running inside the same Pi. Kelpi preserves partial text without claiming response completeness.
