# P06: standard dialogs in interactive Pi

P06 is a negative structured-dialog feasibility result. In Pi 1.10.0, an independent observer extension saw lifecycle notifications for dialogs opened by another extension, but the documented interactive extension contract does not provide a dialog ID, contents, or a resolver for that observer. Keep these dialogs in the terminal. This packet does not implement chat dialog support.

## Rerun

On Linux x86-64, run:

```sh
python3 docs/evidence/p06/probe.py
```

The check verifies the SHA-256 `55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4` of the direct Pi 1.10.0 executable at `/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi`. It does not use a PATH Pi. As in [P04](../p04/README.md), an inherited seccomp filter denies non-Unix sockets opened through the native x86-64 `socket` system call, and the script checks IPv4 denial. This is defense in depth for trusted fixtures, not a general sandbox. Pi runs with a scrubbed environment, private temporary home and agent directory, `--offline`, `--no-tools`, disabled resource discovery, and explicit `p06-local/p06-synthetic` provider at loopback port 1 with a dummy key. It sends no model prompts. The script starts Pi directly in a PTY, terminates and waits for it in `finally`, and removes the temporary directory. No Core, SSH, production session, credentials, or model server is used.

The fixture extension registers `/p06` and awaits the public `ctx.ui` methods. The separate observer subscribes to documented lifecycle events and writes their unmodified event objects into a private temporary JSONL file. The PTY driver issues the commands, waits for both the event and rendered title, then enters real terminal keys. It asserts six callback results, twelve ordered event objects, and unchanged PID and Linux process start ticks after each result. The session ID is taken from the observer's startup context. The callback count is cumulative; the script also asserts exactly one new callback per case.

## Observed run

At base `c4f6d3923a07c7fc89f7031d9e2c67954d609627`, the command exited 0. Synthetic values and disposable process identifiers only:

```text
select: terminal answer -> 'Alpha', callback count=1
select: terminal cancel -> None, callback count=2
input: terminal answer -> 'hello p06', callback count=3
input: terminal cancel -> None, callback count=4
confirm: terminal answer -> True, callback count=5
confirm: terminal cancel -> False, callback count=6
PASS same Pi PID 2783284, start ticks 17108888; session 01a27956-18ff-73a3-b9eb-5f05b5992358; six callbacks, twelve events; no model prompts
```

For each case the observer saw a start then end event. Both objects contained only `type`, `reason: "ui_prompt"`, `kind` and `title`; the event title was `P06 select`, `P06 input`, or `P06 confirm`. The surrounding log's `pid` is observer-added, not an event field. Select options, confirmation body, input placeholder, response, and an ID were not present. In particular, both select cases had identical start and end payloads despite different outcomes. `confirm` returns `false` for cancellation, indistinguishable from a negative confirmation to the caller. `None` above represents the fixture's JSON encoding of `undefined`.

## Contract and boundary

The pinned [Pi extension contract](https://github.com/earendil-works/pi/blob/23b38e60d3506a7fefc2b31db65e680f4d7a8350/packages/coding-agent/docs/extensions.md#ui_prompt_start--ui_prompt_end) describes these as notification-only, best-effort events, not awaited before showing or closing the prompt. Nested or overlapping prompts coalesce into one outer waiting span. They cannot safely identify every individual dialog or arbitrate a terminal race. `ctx.ui.select`, `input`, and `confirm` are request methods for the extension that opens a dialog, not a documented way for a separate observer to resolve an already-open one. This observation is limited to the pinned version and tested methods; it is not a proof about future versions or private internals.

The pinned [Pi RPC mode](https://github.com/earendil-works/pi/blob/23b38e60d3506a7fefc2b31db65e680f4d7a8350/packages/coding-agent/docs/rpc.md) and [RPC extension UI](https://github.com/earendil-works/pi/blob/23b38e60d3506a7fefc2b31db65e680f4d7a8350/packages/coding-agent/docs/rpc-extension-ui.md) documents describe `extension_ui_request` and an ID-correlated `extension_ui_response` in RPC mode. RPC is a separately started subprocess controlled through JSONL stdin/stdout, not an attach interface to this interactive process. Its request ID is not present in these lifecycle events. No structured reply was attempted because the documented interactive observer contract exposes no supported resolver. Terminal keystrokes in this experiment are not structured replies.

A viable upstream interactive interface would need an authoritative per-dialog stable ID and typed prompt data, a public answer/cancel operation, and atomic exactly-once resolution with terminal input, including notification when another client resolved it and a defined stale-ID result. It would also need a way to enumerate or recover currently pending prompts on attachment. Keep standard dialogs terminal-only. Keep custom dialogs terminal-only by project policy, not as an experimental result. Do not infer dialog state from screen text for chat. This local test does not cover custom dialogs, nested prompts, SSH, Android, concurrent clients, or a production bridge.
