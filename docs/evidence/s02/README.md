# Verify S02 against a disposable Pi session

The probe runs Kelpi's `PiSessionClient` with the pinned herdr-kt JVM transport over loopback SSH. It starts an interactive Pi with the S02 fixture extension, a synthetic model, OpenSSH, and herdr-core. A second herdr-core client attaches as an observer. The probe does not use a production host, credentials, model, or session.

## Run the historical probe

This is historical S02 evidence. It does not verify the current release. For the current app, see the [relay-free Pi evidence](../r01/relay-free-pi.md) and the [local Pi extension and bridge test](../../../host/README.md#verify-the-extension-locally).

Use the S07 revision `2698583`, which records the v4 result below, for both the runner and app sources. The current runner cannot build against the current app sources: it omits the transport and the adapter and contract have changed. Do not mix the current runner or app sources with the historical checkout.

On Linux, create a separate checkout and enter it:

```sh
git clone /path/to/kelpi /path/to/kelpi-s02
git -C /path/to/kelpi-s02 checkout --detach 2698583
cd /path/to/kelpi-s02
```

Follow the development shell and SDK pin procedure in that checkout's `AGENTS.md`. The runner requires a local herdr-kt Git repository containing commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. Put `herdr-core` 0.1.23, `ssh`, `sshd`, and `ssh-keygen` on `PATH`. The probe checks Pi 1.10.0 at the pinned Nix store path in `probe.py`. The Gradle wrapper and JVM dependencies must be cached because the temporary build runs offline.

```sh
bash docs/evidence/s02/run.sh /path/to/local/herdr-kt
```

The historical runner validates or publishes the SDK pin to its checkout's `.herdr-maven`. It builds the adapter and S01 contract from that checkout in a temporary Gradle project and checks both source hashes after the run. The Python fixture and Pi bridge are derived from [P05](../p05/README.md).

## Reconnect protocol

`prompt-v4` sends version 4, a request ID, a fresh random token, the expected Pi identity, the text, and `priorToken`. A continuation uses the token from its preceding verified receipt and must still be on that receipt's leaf. A newly attached client sends a null `priorToken` and an `attachPermit` from read-only identity discovery. The bridge issues a permit only while Pi is idle and its slot is empty or settled. It keeps one permit for the current identity. It retires the permit and the continuation token on dispatch, a leaf change reported by `session_tree`, successful compaction, or `message_start` for a user or custom message. Returning to a previous leaf does not restore permission to write. A revoked permit or continuation token gets `stale attachment`, which allows the adapter to refresh without resending. A bare null `priorToken` is accepted only while the slot is empty.

The helper and bridge use the authenticated SSH connection and private Unix socket. Before dispatch the bridge requires exact current identity, idle Pi, and a request ID and token it has not used. It submits the text through Pi's `sendMessage` API as a displayable custom message with the token in message details, not through the terminal user-input pipeline.

The bridge checks the token at `before_agent_start`. It acknowledges the request only after the matching custom message appears both in the active branch and in Pi's model context. An identical terminal prompt has no token. Competing user input interrupts the tracked run instead of adopting the other response. If the custom message changes or disappears before settlement, the bridge cannot report settled status for it.

`{"op":"status","version":4,"requestId":"…","token":"…"}` requests the settled result. Both the stream and status return the same receipt: `kind` is `settled`, followed by `version`, `requestId`, `token`, `acceptedIdentity`, `settledIdentity`, and `text`. Each identity contains `pid`, Linux `startTicks`, `sessionId`, and `leafId`. The bridge serves status only while Pi is on the leaf it captured at settlement. Returning to that leaf allows status again without restoring the continuation token for writes.

The adapter requires one complete receipt. It compares all fields of `acceptedIdentity` with the original selection and compares the stable fields of `settledIdentity` with that same selection. The current leaf may advance as the original run settles. Records use compact JSON lines; a round-trip check rejects duplicate keys instead of applying last-key-wins parsing. Invalid, mismatched, legacy, or missing status leaves the run `Interrupted`. `reconnect` only requests status for the original binding. After a definitive stale rejection, the adapter can read identity again and update the cursor only for the same terminal, process, and Pi session. The rejected Send does not submit again. A new Send needs a separate user action.

## What the probe checks

| Case | Expected result |
| --- | --- |
| Complete | Kelpi receives acceptance and `synthetic ` before the model emits the second fragment, then settles with the full text. |
| Lost acknowledgment | The helper consumes acceptance without forwarding it. Kelpi returns `Unknown`, then retrieves the settled text from the original run. |
| Mid-stream drop | The helper closes after the first fragment. Kelpi preserves that fragment and retrieves the full settled text. |
| Mismatch | Wrong request ID, token, original leaf, PID, start ticks, or session ID cannot settle the run. Legacy, malformed, and duplicate-key replies also fail. Moving the real Pi session off its settled leaf prevents recovery. |
| Same-text input | A terminal client sends the exact same text while the model is paused. Pi runs both prompts, but Kelpi neither settles from the terminal prompt nor replays its own. |
| Mutation | An extra Pi hook replaces the custom message token. The adapter cannot verify acceptance or recover its response. |
| Fresh attachment | A new adapter discovers the same Pi after a confirmed turn and sends another prompt. |
| Peer input between turns | A peer turn moves the leaf. The stale Send does not reach Pi. Read-only discovery permits a second explicit Send on the new leaf. |
| Branch return | Pi leaves and returns to the same leaf without identity discovery in between. Both old write credentials are rejected. The original receipt is still readable. Fresh discovery permits a new Send and normal continuation. |

The fixture checks that the observer sees the synthetic response in the original Pi process. It also checks the model call count, the Pi session ID and process start ticks, and one token-bearing custom message per valid submission. A duplicate-key prompt request must be rejected before the valid prompt is sent.

## Recorded result

The v4 cases passed against Pi 1.10.0 and herdr-core 0.1.23 on Linux. The adapter and S01 contract source hashes matched before and after the probe. In the peer-input case, the fixture observed two completed turns before offering the second explicit Send. Only the second Send added another Kelpi prompt.

With the bridge at `bbefb56`, both an old permit and an old continuation token independently started a new run after Pi returned to the same leaf. With the fix, both requests got `stale attachment` and neither reached the model. Status returned the original receipt. Only the first Send, the Send after fresh discovery, and its continuation reached the model.

## Limits

This evidence covers one in-memory run in a startup-configured Pi on a loopback host. It does not establish Android runtime behavior, production routing or authorization, or recovery across Pi restarts. The fixture trusts the host, the helper, and code loaded into the Pi process. The token correlates a run across authenticated SSH connections; it does not isolate untrusted extensions running inside the same Pi. Kelpi preserves partial text without claiming response completeness.
