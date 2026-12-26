# Issue #198 replay evidence

The common runner was checked on an x86-64 Linux host with KVM on 2026-12-26. Both scenarios used isolated ADB and fresh disposable SSH guests. The runners reported Android 16, API 36, build `BE2A.250530.026.D1`, emulator `37.3.9.0`, and Core `0.1.23`. The APKs used published herdr-kt `0.4.0`.

| APK | Built checkout | APK SHA-256 |
| --- | --- | --- |
| [#197 CI artifact](https://github.com/yDog-1/kelpi/actions/runs/51940793590/artifacts/17909750868) | `a2d94a4a1cbb618f500123bf3267b8f0e674b0d1` | `efcd94708a6f971102f6c86bb006fd127e0f9e7ce03b0f6264f20912a6c6ebbd` |
| [#195 CI artifact](https://github.com/yDog-1/kelpi/actions/runs/51931331952/artifacts/17905602097) | `a3492aee9c1d28df8e7b7d9aee40c9eacc6a1d4b` | `c7f0e45c64aa586e40dd65bcb4a4bd6843c6377bcc970665aff7c0371d60fcda` |

## W01 on the #195 APK

**Pass.** The driver tapped **Send** in the stale Space selection. The fixture held the document update from version 2 to version 3, and the trace recorded unchanged `terminal.get` and `doc.get` replies, including version 3 without the terminal. Kelpi showed the exact Space membership refusal and kept the draft. Pi and the model received nothing from the stale tap. After the update was released, the explicit **All terminals** action delivered the marked draft once, with no later replay. Both cleanup checks passed and the common command exited zero.

## Inbox on the #195 and #197 APKs

**Pass on each APK.** The original Pi exited and the old route showed **This agent is no longer available.** without a composer or Send. The shell and Core terminal stayed the same. The replacement Pi had a new process and session. Inbox stayed open until an explicit tap, then opened the replacement with an empty composer. The original session history stayed unchanged, and the final interaction wrote no replacement or control session history and made no model requests. Both cleanup checks passed and the common command exited zero.

## W01 on the #197 APK

**Pass in the follow-up run with W01 alone.** The common command used the same #197 APK bytes as the earlier runs. No Inbox replay ran alongside it. After the stale Send tap, the trace recorded unchanged `terminal.get` replies for the same live Pi and an unchanged `doc.get` reply at version 3 without that terminal. Kelpi showed the exact membership refusal and kept the draft. The stale tap produced zero deliveries to Pi and the model. After the event was released, an explicit **All terminals** send delivered the marked draft once, with no later replay. Both cleanup checks passed and the command exited zero.

### Earlier runs alongside Inbox

**Did not pass.** The driver staged the draft, parked Pi, held the newer membership event, and tapped the stale Send. The draft returned and **Send failed.** appeared, but the exact membership refusal was not observed. The tap trace did not show the required `doc.get`. The replay did not run the explicit-send positive control. Both namespace and scratch cleanup passed.

The original W01 runner at `c817aa1` also did not show the exact refusal on this APK. In both attempts, W01 ran alongside Inbox in separate leases. The successful #195 W01 run and the #197 follow-up did not overlap another replay. The APK source trees differ only under `docs`. The solo pass establishes that the #197 bytes can pass without a concurrent replay. It does not establish that concurrency caused the earlier failures. Neither the generic failure nor the retained draft counts as a pass.

## Controls

- A wrong expected APK digest was refused with exit status 2 before lease setup. The private log remained after the Nix shell exited.
- On an Inbox run with a deliberately failing emulator executable, the product check did not run and the command exited 1. Both cleanup checks passed.
- The historical W01 probe and both current inner entry points rejected nonisolated entry without attempting mutations. The offline W01 and Inbox checks passed.

These are emulator results, not [physical-device results](../r01/physical-device-check.md) or release authorization.
