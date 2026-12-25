# Single-host SSH reconnect transitions

This is the review contract for [issue #152](https://github.com/yDog-1/kelpi/issues/152). It applies to one saved host in the ordinary Kelpi launcher. It follows the [background operation and Pi requirements](requirements.md), [R01 release checks](roadmap.md#r01-public-release-checks), and the no-replay checks from P05 and S05. It does not specify multi-host behavior or when Android keeps the connection service alive. See the [device checks for #114](evidence/b02/README.md) and the [completed-reply regression for #121 and #123](evidence/r01/automatic-ssh-reconnect.md).

## States and event ownership

- **Disconnected:** No live connection or automatic retry. An explicit **Connect** can start a new connection for the saved host. Launch, reboot, and restored network access do not count as **Connect**.
- **Connecting:** The first attempt is opening SSH and loading Core sessions.
- **Ready:** Core is connected and has returned current session data. Individual chat targets still need verification.
- **Backoff:** Recovery is waiting for cleanup or for one scheduled retry. No live client is available.
- **Reconnecting:** One recovery attempt is opening SSH and refreshing Core sessions. The launcher can show **Reconnecting** for both this state and **Backoff**.
- **Disconnecting:** The connection is no longer available for use. Local cleanup is still running.
- **Failed:** A connection failed and no automatic retry is pending. An explicit **Connect** can start a new connection.

An accepted **Connect** starts a logical connection. Disconnect or terminal failure ends it. Its first attempt and each retry are distinct. Results belong to their originating attempt. Each scheduled retry belongs to the logical connection that scheduled it and is valid at most once. These identities describe which events may take effect. They do not require explicit IDs or callbacks in the implementation.

Host trust and Pi identity are separate from the connection phase. A host trust failure can block use even while an existing Core connection remains open. A matching SSH pin does not prove that a Pi target is still the same process.

## Transition rules

An **ignored** event has no effect on the current connection. Kelpi still disposes of unused resources carried by a stale success. A **rejected** action is unavailable or returns a failure. It never falls back to a different host or Pi.

Recovery is allowed only for an active logical connection with retry budget left, no trust block, and a retryable failure such as a dropped transport or a timeout. Authentication failure and host verification failure are not retryable. A retry starts only if Android permits the connection to run. Apply `SSH-08` before any other retry rule and `SSH-09` or `SSH-10` before any rule that handles a current result.

| Rule | Starting state | Event | Guard | Next state | Expected effects |
| --- | --- | --- | --- | --- | --- |
| `SSH-01` | Disconnected or Failed | Explicit Connect | The saved profile is available and no previous connection is still stopping. | Connecting | Start one attempt for that profile. Verify the saved host pin. Do not restore pending input from a stopped connection. |
| `SSH-02` | Connecting or Reconnecting | Attempt succeeds | The attempt is current, the host pin matches, and the Core session list has loaded. | Ready | Publish only the fresh client and session data. On reconnect, apply `SSH-12` to `SSH-14` to the old chat and turn. |
| `SSH-03` | Connecting or Reconnecting | Attempt fails for a reason other than host trust | The attempt is current. | Backoff if a reconnect failure is retryable and another retry is allowed. Failed otherwise. | Close the failed attempt. Schedule one retry on the Backoff path. Otherwise report failure and wait for an explicit Connect. The first attempt does not retry in this baseline. |
| `SSH-04` | Ready | Core transport is lost or declared unresponsive | The loss is for the current client. | Backoff if recovery is allowed. Failed otherwise, with any existing trust block retained. | Revoke the old client and terminal access. Close local resources without ending the remote process. If recovery is allowed, schedule one retry after cleanup. |
| `SSH-05` | Backoff | Scheduled retry is delivered | It is still pending for the current logical connection. Recovery is allowed and cleanup has finished. | Reconnecting | Consume the retry before opening one new attempt with the same saved profile and pin. |
| `SSH-06` | Any | Duplicate Connect or extra retry delivery | For Connect, a connection already owns the work or is still stopping. For a retry, no matching eligible retry is pending. | Unchanged | Ignore the duplicate at the connection owner. Do not open another attempt, enqueue another retry, or replace the client. |
| `SSH-07` | Any | User cancels, disconnects, or explicitly exits | Applies to the current connection, if any. | Disconnecting until cleanup completes, then Disconnected. Disconnected directly if there is nothing to clean up. | Invalidate the current attempt and pending retry. Close local resources and stop the connection's background operation. Do not abort Pi, kill its terminal, or remove its Core record. |
| `SSH-08` | Any | Queued retry is delivered after stop | The retry belongs to a stopped logical connection, even if an explicit Connect has since started another. | Unchanged | Ignore it. Do not open SSH, start background operation, or schedule another retry. |
| `SSH-09` | Any | Stale success | The attempt was canceled, superseded, or already completed. | Unchanged | Ignore the result and close any unused transport it returned. Do not publish a session or replace the current client. |
| `SSH-10` | Any | Stale failure | The attempt was canceled, superseded, or already completed. | Unchanged | Ignore the failure, including a stale host trust error. Do not change current trust, report a current failure, or schedule a retry. |
| `SSH-11` | Connecting, Reconnecting, or Ready | Current SSH open fails host verification | The host key is unknown or does not match the saved pin. | Disconnected with a trust failure for a Core open. Ready with access blocked if only a separate Pi channel failed and Core is still live. | Reject the open before authentication or command execution. Do not retry automatically or accept a new pin. Block chat and terminal access until verification of the saved pin succeeds or the user completes separate host setup. |
| `SSH-12` | Ready after reconnect | Fresh discovery finds the previous Pi in the original view | The saved host, Core terminal, Pi PID and start time, and Pi session ID match. | Ready | Restore only that selection and its own turn and draft. A visible selection does not authorize input. Verify the current attachment, branch, and space membership if applicable before sending. |
| `SSH-13` | Ready after reconnect | Fresh discovery cannot verify the previous Pi, or the user tries to send through a stale selection | Pi identity does not match or cannot be verified, or a scoped send lacks verified membership. | Ready without usable input through that selection | Do not select a replacement. Reject input for the old selection before writing to Pi. The user can choose an available target explicitly. |
| `SSH-14` | Ready loses transport, then returns to Ready | Recovery follows an interrupted send | The original request might have been accepted. | Connection follows `SSH-04` and `SSH-02`. The turn stays unconfirmed until there is matching evidence. | Refresh session state without resending input. Keep a known completed reply for the same Pi. Otherwise check status only against the verified original Pi and request. Do not treat missing confirmation as proof that Pi did not receive the input. |

## Open product decisions

- **Retry policy.** Should the first failed Connect retry automatically? After a live connection drops, how long should Kelpi retry, and should a network change resume recovery after the budget runs out? The table uses the current manual restart behavior for the first failure. It does not set delay values or a retry count.
- **Unconfirmed turns.** When should Kelpi check status automatically, and when should it require the user to tap **Reconnect** to check the old turn? The no-replay rule applies either way.
- **Unavailable selection.** How long should Kelpi wait for the original Pi and space to reappear, and what should it show while the selection is unavailable? It must not substitute a different target.
- **Stop controls.** Is **Disconnect** sufficient for explicit exit, or should the app offer a separate **Exit** action? Both must stop this logical connection. Home, app switching, and screen lock are not explicit exit.

## Implementation notes and verification limits

- [`ForegroundConnection`](../app/src/main/kotlin/jp/ydog/kelpi/session/ForegroundConnection.kt) uses one job and maps both retry states to `Reconnecting`. The delays are 500 ms, 1 s, 2 s, 4 s, and 8 s. The first failure does not retry. Authentication failure, host trust failure, and exhausted retries stop the loop. Profile removal closes the owner permanently and is not the reversible Disconnect in `SSH-07`.
- Teardown cancels and joins A before B can open. A Connect request during that join does not start B at the connection owner. Tests can release A's result after cancellation, then start B. They cannot deliver A's open result after B starts through this seam. Ordering by join satisfies the isolation rule without overlapping attempts.
- A canceled opener can still return `HostTrustFailure` at the connection owner. `openTransport` checks cancellation and the phase under the owner lock before recording the failure. The stale result belongs to `SSH-10`, not `SSH-11`, and must not block the next connection. The [ordinary saved-host opener](../app/src/main/kotlin/jp/ydog/kelpi/hoststorage/SavedHostSsh.kt) also checks cancellation before classifying failures.
- The launcher and connection notification offer **Disconnect**, not a separate **Exit**. The owner-level stop tests do not establish Android service or notification teardown. The [device checks](evidence/b02/README.md) cover that separately.
- The current chat falls back to the session browser when it cannot restore the old selection. It does not select a replacement. Automatic SSH recovery can restore a completed turn. **Reconnect** in chat checks an unconfirmed turn by status and does not start another SSH recovery loop.

## JVM cross-reference

The [connection sequence tests](../app/src/test/kotlin/jp/ydog/kelpi/session/ForegroundConnectionTest.kt) exercise `SSH-01` through `SSH-11` at the connection owner and check selection and replay effects. The race tests release pending retries in order without requiring specific delays. The [dynamic Core session tests](../app/src/test/kotlin/jp/ydog/kelpi/session/DynamicCoreSessionsTest.kt) cover chat identity and turn recovery for `SSH-12` through `SSH-14`.

| Rules | Test cases and limits |
| --- | --- |
| `SSH-01`, `SSH-02`, `SSH-04`, `SSH-06`, `SSH-07` | `queuedRetryAfterExitIsIgnoredAndExplicitConnectStartsAgain`. Duplicate Connect requests exercise admission while the timer is pending. The owner has no separate entry point for duplicate delivery of a valid timer event. |
| `SSH-08` | `queuedRetryAfterExitIsIgnoredAndExplicitConnectStartsAgain` tests three orders. The timer dispatches before stop but its work is held until stop begins; the timer fires after stop completes; or the timer fires after a new explicit Connect has reached Ready. None of the old deliveries opens SSH or replaces the new client. |
| `SSH-02`, `SSH-04` | `coreEofInterruptsTheOldClientAndReconnectsWithoutReplay` covers stream loss and successful recovery. `silentCoreWaitsForProbeDeadlineThenReconnects` covers an unresponsive stream. |
| `SSH-03`, `SSH-05` | `firstOpenFailureRequiresExplicitConnect` and `retriesTransientOpenButStopsOnAuthenticationFailure` cover failure handling. `defaultRetryPolicyStopsAfterFiveScheduledRetries` separately checks exhaustion of the current default budget. |
| `SSH-09`, `SSH-10` | `cancelledOpenMustFinishBeforeReplacementAndLateResultsCannotPublish` drops a Ready connection, starts retry A, and cancels it during SSH open. A returns late success, timeout, or host trust failure while teardown joins it. The test then starts B and checks that A left no retry or trust error. Unlike an old timer delivery, A's open result cannot arrive after B starts because the owner joins A first. |
| `SSH-11` | `reconnectHostKeyRejectionRemainsBlocked` and `trustFailureOnPromptOpenBlocksBothOperationsWithoutMakingAnUnknownRun`. These inject host verification failures. They do not establish SSH handshake behavior. |
| `SSH-12` to `SSH-14` | `replacementPiIsNotSelectedAndCannotReceiveTheOldSessionSend`, `coreEofInterruptsTheOldClientAndReconnectsWithoutReplay`, `coreReplacementRecoversOriginalPiTurnWithoutReplayingAndKeepsEditedDraft`, and `coreReplacementChecksAnUnacknowledgedTurnAndClearsItsDraftOnlyAfterStatus`. The replacement sequences use the flat browser. `scopedSendRequiresFreshMembershipAndKeepsRejectedDraft` separately covers the space write guard. |
