# Lose the first accepted Pi acknowledgment on Android 8.0

**Passed on one fresh API 26 x86_64 emulator.** Kelpi showed **Send outcome unknown** on the selected turn. One explicit **Reconnect** recovered the exact stopped answer without a second Send.

[Sanitized lease output](lost-pi-ack-api26.txt) · [API 36 counterpart](lost-pi-ack.md) · [API 26 mid-stream SSH cut](interrupted-pi-turn-api26.md)

## What happened

The [bridge context handler](../../../host/pi/kelpi-bridge.ts) found the owned prompt on the session branch and in model context, checked session identity, set the run to `accepted` and called `send`. Only then did the guest hook intercept the real `accepted` frame for the armed prompt on the current subscriber. It destroyed that socket and returned before either writer. The socket had **zero bytes written** at interception and at close. The cumulative audit shows one drop, one close and no other accepted frame.

- **Model held:** One request contained the marker once. Pi had one structured prompt and no assistant entry. Kelpi showed **Connected**, **t2 (selected)**, **Send outcome unknown** and **Reconnect** together.
- **Model released:** Pi recorded one stopped answer. Kelpi still showed the unknown outcome. There was no status request in the stopped sample.
- **After one tap:** This run sampled **Checking response…** before **Response finished** with `W01 reply w01control1798172946044255725` and **Response completeness is unknown.** The audit gained one status request and one settled send.
- **After six more seconds:** The selected UI still showed that exact answer. Counts remained one model request, one prompt and one stopped assistant entry. All four host samples matched live `t2`, Pi PID 906, start ticks 1473, the session header and prompt entry `dc7f3d46`. Android PID was 2857 at both ends.

The probe never asked the relay to cut SSH. The last recorded authenticated `hc connect` tuple matched the original at every sample. This checks manual turn recovery after first-ack loss, not automatic recovery or general response completeness. It establishes neither physical-device behavior nor full R01 or release readiness.

Uninstall, fixture stop and both cleanup traps succeeded. The lease exited 0.

## Manual rerun

Use a scratch copy of `d4fe92c`. Follow [test isolation](../test-isolation.md) and the [W01 prerequisites and store exports](../w01/stale-send/README.md). Use W01's SDK tools, Core 0.1.23, Herdr App 0.1.21 and Pi 1.10.0. Override `W01_IMAGE` with a fresh copy of the trusted local API 26 default x86_64 revision 1 directory outside `/tmp`. Check `source.properties`. Set `apk` to the absolute APK path and verify both digests. Use the [ordinary renderer-enabled APK from 5cb4094](foreground-5cb4094.md), not a rebuild.

```sh
export W01_APK_SHA256=8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf
echo "082079003418387d3c8523b6e88084bcec7cabf7568de4bba6f70ff72a195177  $W01_IMAGE/system.img" | sha256sum -c
echo "$W01_APK_SHA256  $apk" | sha256sum -c
```

Stop on any mismatch. Make all three edits below **before** running `bash docs/evidence/w01/stale-send/replay.sh "$apk" review`. Stock review cuts SSH and tests a different case.

### Android launcher

In [replay.sh](../w01/stale-send/replay.sh), change `target=android-36` to `target=android-26` and `$api == 36` to `$api == 26`. Replace the block from `apk_size=` through the activity start, leaving `python3 ui.py start` and everything after it intact:

```bash
"${device[@]}" install app-debug.apk
"${device[@]}" shell input keyevent 82
"${device[@]}" shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n jp.ydog.kelpi/.MainActivity
echo "API $api ABI $("${device[@]}" shell getprop ro.product.cpu.abi)"
```

Keep the namespace, private ADB, single emulator, serial host key, clean package and reverse checks. Use fresh provisioning and Kelpi keys. Keep the review forced command and [connection recorder](automatic-ssh-reconnect.md). Android reaches guest SSH via 22222 → 22223 → 22222. Provision directly on 22222.

### Guest-only hook

In [fixture.py](../w01/stale-send/fixture.py), immediately before `history = cwd / 'session.jsonl'`, create a guest copy:

```python
        bridge = ROOT / 'probe.ts'
        source = Path(os.environ['STALE_BRIDGE']).read_text()
        for anchor, replacement in [
            ('import { chmodSync,', 'import { appendFileSync, chmodSync,'),
            ('  function send(socket:', r'''  const root = "/home/w01/.w01-stale-send/";
  let dropped = false;
  const audit = (event: object) => appendFileSync(root + "audit", JSON.stringify(event) + "\n");
  function send(socket:'''),
            ('    if (socket.destroyed) return;', r'''    if (socket.destroyed) return;
    const frame = JSON.parse(line);
    if (frame.kind === "accepted") {
      const marker = readFileSync(root + "marker", "utf8").trim();
      if (!dropped && socket === subscriber && run?.phase === "accepted" &&
          marker === run.prompt && /^w01control[0-9]+$/.test(marker)) {
        dropped = true;
        audit({event:"drop", kind:frame.kind, phase:run.phase, marker, pid:process.pid,
          session:run.acceptedIdentity.sessionId, entry:run.entryId, bytes:socket.bytesWritten});
        socket.once("close", () => audit({event:"closed", bytes:socket.bytesWritten}));
        socket.destroy();
        return;
      }
      audit({event:"other-accepted"});
    }
    if (frame.kind === "settled") audit({event:"settled-send", session:frame.acceptedIdentity.sessionId});'''),
            ('if (request.op === "status") {', 'if (request.op === "status") { audit({event:"status"});'),
        ]:
            assert source.count(anchor) == 1
            source = source.replace(anchor, replacement)
        bridge.write_text(source)
```

Pass `'-e', str(bridge)` instead of `'-e', os.environ['STALE_BRIDGE']` to Pi. The snippet uses multiline raw strings for readability. The hook follows the destroyed-socket guard and precedes the size check, `socket.end(line)` and `socket.write(line)`.

### One visible turn

Replace [scenario.sh](reconnect/scenario.sh) with the following probe. Keep the stock loopback model: it logs the request before waiting up to 60 seconds for removal of `hold`. Never create the relay's `cut` file. Keep Kelpi visible. Each host sample uses `stale-send verify` for live terminal, process start ticks and counts, then compares the entire fixture identity, session header and structured prompt with the held sample.

```bash
pid=$("${device[@]}" shell pidof jp.ydog.kelpi)
echo "Android PID $pid"
sample() {
  ssh_guest "set -e; cd ~/.w01-stale-send; cmp original connection; stale-send verify '$control' 1; python3 - '$1'" <<'PY'
import json, sys
from pathlib import Path
stage = sys.argv[1]
e, = json.loads(Path('state.json').read_text())
rows = list(map(json.loads, Path(e['sessionFile']).read_text().splitlines()))
h = rows[0]
p, = [r for r in rows if r.get('type')=='custom_message' and r.get('customType')=='kelpi-s02-prompt']
a = [r['message'] for r in rows if r.get('message',{}).get('role')=='assistant']
events = list(map(json.loads, Path('audit').read_text().splitlines()))
print(stage, 'audit', events)
assert [v['event'] for v in events] == ['drop','closed'] + (['status','settled-send'] if stage in ('recovered','final') else [])
d = events[0]
assert d['bytes']==events[1]['bytes']==0 and d['pid']==e['pid'] and d['entry']==p['id'] and d['session']==h['id']
assert d['marker']==Path('marker').read_text().strip()
assert h['type']=='session' and len(a)==int(stage!='held')
if a:
    assert events[-1].get('session',h['id'])==h['id']
    assert a[0]['stopReason']=='stop' and ''.join(c['text'] for c in a[0]['content'] if c['type']=='text')=='W01 reply '+d['marker']
identity = [e,h,p]
if stage=='held': Path('baseline').write_text(json.dumps(identity))
assert identity==json.loads(Path('baseline').read_text())
print(stage, 'connection unchanged', 'live', e['terminal'], e['pid'], e['startTicks'], h['id'], p['id'], 'assistant',len(a),'hold',Path('hold').exists())
assert Path('hold').exists()==(stage=='held')
PY
}
screen() {
  python3 - "$1" "$control" <<'PY'
import time,sys
from ui import nodes,find,load,tap
from review import PHASES
stage, token=sys.argv[1:]
selected=load()['address']+' (selected)'
answer='W01 reply '+token
deadline=time.monotonic()+30
while time.monotonic()<deadline:
    ns=[n for n in nodes() if n.get('package')=='jp.ydog.kelpi']
    labels=[x for x in ('Connected',selected,*PHASES,'Checking response…','Reconnect','Response completeness is unknown.',answer) if find(ns,'text',x)]
    print(stage,labels,flush=True)
    assert PHASES[-2] not in labels
    if {'Connected',selected}<=set(labels):
        phases=set(labels).intersection(PHASES)
        if stage in ('held','stopped'):
            if phases=={PHASES[-1]} and 'Reconnect' in labels and answer not in labels:
                if stage=='stopped':
                    tap(find(ns,'text','Reconnect'))
                    print('Tapped Reconnect once')
                break
        elif phases=={'Response finished'} and answer in labels:
            break
else: raise RuntimeError(stage)
PY
}
ssh_guest "cd ~/.w01-stale-send && test -s connection && cp connection original && echo '$control' > marker && touch hold"
python3 review.py send "$control"
ssh_guest 'cd ~/.w01-stale-send && timeout 20 bash -c "until test -s requests.jsonl; do sleep .1; done"'
screen held
sample held
ssh_guest "rm ~/.w01-stale-send/hold && stale-send completed '$control'"
sample stopped
screen stopped
screen recovered
sample recovered
sleep 6
screen final
ssh_guest "stale-send completed '$control'"
sample final
last=$("${device[@]}" shell pidof jp.ydog.kelpi)
echo "Final Android PID $last"
[[ $pid == "$last" ]]
app_cleanup_failed=0
"${device[@]}" uninstall jp.ydog.kelpi || app_cleanup_failed=1
ssh_guest 'stale-send stop' || app_cleanup_failed=1
echo "app and fixture cleanup failures=$app_cleanup_failed"
product="observation result 0"
result=$app_cleanup_failed
```

The UI pass criterion is the exact finished answer on the selected, connected terminal in both recovery snapshots. The probe logs **Checking response…** and **Response completeness is unknown.** when visible but does not require either label for a pass. Require successful uninstall, fixture stop, namespace and scratch cleanup and exit 0. Discard the lease after any failure. Do not publish raw UI dumps, session files, keys or bridge frames.
