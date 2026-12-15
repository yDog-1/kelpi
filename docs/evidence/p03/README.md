# P03: native structured access to an interactive Pi session

At Pi 1.10.0, the documented native interfaces do not provide an attach operation for an already-running interactive process. This probe received no structured event and could not submit an RPC command to that process through those interfaces. A fresh RPC process accepted structured commands and emitted a structured event. This result does not rule out undocumented interfaces or an extension loaded into the interactive process. P04 tests the extension path separately.

## Evidence and limits

| Path | Test or source finding | Result |
| --- | --- | --- |
| Interactive terminal | Start Pi in an isolated Core PTY, obtain its session ID with `/session`, and submit an RPC `get_state` JSON record as terminal input. | Pi reported that no API key was available instead of returning an RPC response. The original PID and Linux start ticks remained unchanged. No structured event channel was available to subscribe to. |
| Fresh RPC | Start another Pi with `--mode rpc --no-session`; send `get_state` and a local `bash` command. | Both commands succeeded. The client received a `bash_execution_update` JSON event containing the synthetic marker. This was a different PID, not an attachment. |
| JSON mode | The documented interface takes prompts at startup, streams JSONL, and exits. | It does not accept later commands or document attachment to an interactive process. |
| SDK | The documented SDK embeds an agent in its own Node.js or Bun process and creates a session object. | It does not document attaching to the existing interactive process. The SDK was not executed in this probe. |
| Session file | The CLI can open a session file at startup. | Opening persisted history in another process is not live attachment, and this probe does not test it. |

The interactive test establishes that sending RPC JSON to the terminal is not a supported RPC channel. It does not test a separate undocumented endpoint. The RPC event is shell output, not an assistant response; no model streaming, SSH, reconnect, multi-client writes, or P05 behavior is demonstrated.

## Rerun

On Linux with Python 3, herdr-core 0.1.23 on `PATH`, and the pinned Nix store Pi executable present:

```sh
python3 docs/evidence/p03/probe.py
```

The executable is `/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi` with SHA-256 `55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4`. The probe checks the executable hash and the Pi and Core versions. It must not invoke a launcher that loads credentials. It creates a temporary home, agent directory, session path, and Core socket; clears inherited configuration and credentials; disables resource discovery and startup network operations; and stops its isolated Core on exit. The submitted terminal JSON triggers a no-key error, not a model call. The fresh RPC `bash` command executes only `printf` locally.

Two retained runs exited 0. One sanitized result was:

```text
interactive: /session confirmed; RPC get_state submitted as terminal text, no JSON response
interactive identity: pid=2284997 start_ticks=16853611 session=01a2792f-24c5-7014-aa5a-1492fbae5015
fresh RPC: pid=2286370; get_state and bash accepted; bash_execution_update received
PASS: original interactive PID and start ticks unchanged
```

The IDs are from a disposable session. The probe checks identity while the fresh RPC process runs. It does not infer identity from the session file.

## Pinned primary references

- Pi v1.10.0 [CLI integration](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/cli-integration.md): interactive, JSON, and RPC modes and their process lifetimes.
- Pi v1.10.0 [RPC mode](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc.md): subprocess stdin and stdout framing.
- Pi v1.10.0 [RPC commands](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc-commands.md#bash): local `bash` command and `bash_execution_update` event.
- Pi v1.10.0 [SDK](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/sdk.md): in-process session creation and event subscription.
- Pi v1.10.0 [command line](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/cli.md): session startup options.
- [P01 fixture](../p01/README.md): pinned Core version and the separate terminal observer baseline.
