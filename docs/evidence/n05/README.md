# N05: Local host event probe

Run from the repository root on Linux with Python 3, `herdr-core` 0.1.23 on `PATH`, and the pinned Pi 1.10.0 executable from [N01](../n01/README.md). Run without Python optimization so the assertions stay enabled.

```sh
python3 docs/evidence/n05/probe.py
```

The probe reuses N01's Pi executable hash check, Core RPC helpers, and loopback model fixture. It starts a real interactive Pi in a disposable Core session with a synthetic prompt and model response. The collector subscribes over the temporary Core socket and posts to a loopback HTTP sink. There is no SSH connection. The probe stops the test Core server and removes the temporary home on exit.

Run `python3 -B docs/evidence/n05/test_probe.py` to check that a `foreground` event with `data: null` between `working` and `done` still produces exactly one completion request.

## Observed on Linux x86-64

- A live Pi `working` status followed by `done` produced exactly one HTTP request body. The sink compared the captured bytes against `{"id": "<random probe ID>", "kind": "completion"}`. No prompt, response, tool content, status text, or terminal address was present.
- A second subscription opened while Pi was still `done`. Its snapshot produced no alert. The sink still held exactly one request after both subscriptions saw Pi exit.
- A standard confirmation produced `blocked` with `kind=permission` and a synthetic title. The completion collector sent no alert for it. This covers one confirmation, not all input waits.

`done` is a Core status, not proof of task success. The probe does not test a push provider, Android, or delivery on a locked phone. N05 remains open.
