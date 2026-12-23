# HC01 Core operation source inventory

This fixed historical inventory records the ordinary Android app at Kelpi commit `aa0fe2b`. Its dispositions and milestone references describe that snapshot, not current status. It does not establish HC02 or HC03 acceptance. See the [roadmap](../../roadmap.md) for current status and evidence. **Available** means the app wires the operation. **Planned** refers to the Core coverage milestone at that revision. **Later** means the operation is outside that milestone. **Internal** means the operation is not a user-facing control.

## Sources and scope

- Core reference: [commit `d21484342a1431b018f41e753b328ad049983649`](https://github.com/herdrdev/herdr-core/tree/d21484342a1431b018f41e753b328ad049983649). `hc --version` reports `hc 0.1.23`. `hc schema` emits the OpenRPC method list below.
- SDK reference: herdr-kt [v0.1.1 commit `2d6fc3c5b16c338f02b994505e84517273900163`](https://github.com/yDog-1/herdr-kt/tree/2d6fc3c5b16c338f02b994505e84517273900163). Its [generated RPC declarations](https://github.com/yDog-1/herdr-kt/blob/2d6fc3c5b16c338f02b994505e84517273900163/src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/generated/TemplatesRpc.kt) define the typed calls below. `rpc.discover` returns raw `JsonElement`, and `hello` is also available as the session handshake. The SDK's pinned OpenRPC input matches the Core 0.1.23 schema. The SDK also offers [preview management calls](https://github.com/yDog-1/herdr-kt/blob/2d6fc3c5b16c338f02b994505e84517273900163/src/commonMain/kotlin/jp/ydog/herdr/kt/rpc/preview/ManagementRpc.kt), which use a newer candidate schema and are not Core 0.1.23 schema methods. `HerdrSession.call` is the raw escape hatch, not proof that a particular operation is supported by Core.
- Android source: [`CoreConnection.sessions`](https://github.com/yDog-1/kelpi/blob/aa0fe2b/app/src/main/kotlin/jp/ydog/kelpi/session/CoreConnection.kt) calls `TerminalListRpc.list`. [`TerminalAttachment`](https://github.com/yDog-1/kelpi/blob/aa0fe2b/app/src/main/java/jp/ydog/kelpi/session/TerminalAttachment.kt) uses `TerminalAttachRpc.attach` and stream input, resize, and close. [`ChatController.select`](https://github.com/yDog-1/kelpi/blob/aa0fe2b/app/src/main/kotlin/jp/ydog/kelpi/chat/ChatController.kt) selects an option; this does not establish HC02's two-live-chat behavior. The terminal renderer depends on the selected build configuration.

Each row names one Core 0.1.23 schema method. Typed names refer to SDK objects in the generated declarations. No row below relies on a preview API.

| Core RPC | SDK v0.1.1 | Android disposition |
| --- | --- | --- |
| `hello` | `HelloRpc.connect`, `HelloRpc.result` | Internal. `HerdrSession.connect` negotiates the connection. |
| `server.status` | `ServerStatusRpc.status` | Later. No Android control. |
| `server.stop` | `ServerStopRpc.stop` | Later. No Android control. |
| `server.restart` | `ServerRestartRpc.restart` | Later. No Android control. |
| `terminal.run` | `TerminalRunRpc.run` | Planned in HC03. No Android start control. |
| `templates.list` | `TemplatesRpc.list` | Later. No Android template picker. |
| `terminal.list` | `TerminalListRpc.list` | Available for session discovery via `CoreConnection.sessions`; HC02 switching remains unverified. |
| `terminal.get` | `TerminalGetRpc.get` | Internal. `CoreConnection.sessions` and the host relay check the configured Pi terminal's identity. |
| `terminal.kill` | `TerminalKillRpc.kill` | Planned in HC03. No Android kill control. |
| `terminal.rm` | `TerminalRmRpc.rm` | Planned in HC03. No Android remove control. |
| `terminal.keep` | `TerminalKeepRpc.keep` | Later. No Android control. |
| `terminal.label` | `TerminalLabelRpc.label` | Later. No Android control. |
| `terminal.read` | `TerminalReadRpc.read` | Later. No Android read RPC control. |
| `terminal.attach` | `TerminalAttachRpc.attach` | Available in renderer-enabled builds through `TerminalAttachment`; stream input and resize use the attached channel. |
| `terminal.send` | `TerminalSendRpc.send` | Later. No Android send RPC control. Terminal stream input is separate. |
| `terminal.wait` | `TerminalWaitRpc.wait` | Later. No Android control. |
| `terminal.keys` | `TerminalKeysRpc.keys` | Later. No Android keys RPC control. Terminal stream input is separate. |
| `terminal.interrupt` | `TerminalInterruptRpc.interrupt` | Later. No Android interrupt RPC control. |
| `terminal.put` | `TerminalPutRpc.put` | Later. No Android file transfer control. |
| `terminal.put_begin` | `TerminalPutBeginRpc.putBegin` | Internal upload protocol. No Android file transfer control. |
| `terminal.put_chunk` | `TerminalPutChunkRpc.putChunk` | Internal upload protocol. No Android file transfer control. |
| `terminal.put_finish` | `TerminalPutFinishRpc.putFinish` | Internal upload protocol. No Android file transfer control. |
| `terminal.put_abort` | `TerminalPutAbortRpc.putAbort` | Internal upload protocol. No Android file transfer control. |
| `machine.exec` | `MachineExecRpc.exec` | Later. No Android control. |
| `file.read` | `FileReadRpc.read` | Later. No Android control. |
| `file.write` | `FileWriteRpc.write` | Later. No Android control. |
| `file.edit` | `FileEditRpc.edit` | Later. No Android control. |
| `doc.get` | `DocGetRpc.get` | Later. No Android document control. |
| `doc.set` | `DocSetRpc.set` | Later. No Android document control. |
| `events.subscribe` | `EventsSubscribeRpc.subscribe`, `Events.subscribe` | No Android Core event subscription. A snapshot or explicit refresh can support HC03. |
| `machine.add` | `MachineAddRpc.add` | Later. No Android Core machine registry control. |
| `machine.list` | `MachineListRpc.list` | Later. Saved Android SSH hosts are separate from the Core machine registry. |
| `machine.connect` | `MachineConnectRpc.connect` | Later. No Android Core machine connection control. |
| `machine.rename` | `MachineRenameRpc.rename` | Later. No Android Core machine registry control. |
| `machine.rm` | `MachineRmRpc.rm` | Later. No Android Core machine registry control. |
| `rpc.discover` | `RpcDiscoverRpc.discover` returns raw JSON | Internal. No Android discovery control. |

## Lifecycle and gaps

The SDK has typed calls for all three HC03 operations. That is not an Android implementation or a live interoperability result. `terminal.run` starts a program, `terminal.kill` ends it, and `terminal.rm` removes a finished terminal record. Removal is not detach. Closing an attached stream or disconnecting Kelpi must not kill the process or remove its record. HC03 must verify those distinctions with a second Core client. Use `terminal.list` with `all=true` or framed events to observe the finished record. Do not retry an uncertain `terminal.run` outcome as though it were confirmed to have failed.

The [historical host relay](../r01/kelpi-relay) forwards bytes on the `kelpi-s05-core` connection to the configured Core socket; it does not filter RPC names. Its separate Pi path checks one configured terminal's identity. The Core forwarding path is therefore compatible in shape with run, kill, and rm, but that shape alone did not verify lifecycle or observer behavior. It does not imply that current HC03 uses this relay. A new terminal does not automatically acquire the relay's configured Pi binding.

Core 0.1.23's schema has no spaces, tabs, or panes layout RPC. Herdr App layout is separate from Core terminal records and Android's local selection. L01 must determine how Herdr App stores and shares layouts before Kelpi writes one. Generic `doc.get` and `doc.set` do not establish a layout contract or safe concurrent editing. This is a Core schema and interoperability gap, not an SDK typed-call gap.

`hc schema`, `hc connect`, local server startup, and `hc update` are CLI entry points, not additional schema RPCs. The CLI's interactive picker and detach key are CLI behavior, not Core layout or Android controls. CLI `machine login` and `machine update` must not be inferred to have same-named Core RPCs. SDK preview management operations are not evidence that this Core schema supports them.

## Check the inventory

With Python 3 and Core 0.1.23 on `PATH`, run the independent inventory checker:

```sh
python3 -B docs/evidence/hc01/check_inventory.py docs/evidence/hc01/README.md
```

The check compares the RPC rows against `hc schema`. It does not establish Android behavior, relay interoperability, or acceptance of any milestone.
