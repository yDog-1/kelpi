# Verify placement in an existing Herdr App Space

For the separate versioned creation and desktop rename probe, see [creation evidence](creation.md).

Start a terminal with `herdr.space` set to an existing Space ID. Check that Herdr App adds the terminal once and preserves a nearby desktop rename. [W01](../w01/README.md) separately verifies Android browsing and desktop parking. This probe does not run Kelpi.

## Start an isolated runtime

Use Linux with user namespaces, Bash, `unshare`, `mount`, `ip`, `jq`, Python 3, Xvfb, Herdr App 0.1.21, and Core 0.1.23. Put `hc`, `herdr-app`, and `Xvfb` on `PATH`. Do not use an existing Core, desktop window, or host.

1. In your original shell, create a scratch directory and enter private mount, PID, and network namespaces. The PID namespace ends with the inner shell and stops any processes left inside.

   ```bash
	scratch=$(mktemp -d /tmp/kelpi-l01.XXXXXXXX)
	env -i PATH="$PATH" LANG=C.UTF-8 \
	  unshare -Ur -m -n -p -f --kill-child --mount-proc \
	  bash --noprofile --norc -i -s -- "$scratch"
   ```

2. In the inner shell, bind the scratch directory over `/tmp`. Check that the namespace has only loopback and no routes before you start Core. Stop if a check fails.

   ```bash
	umask 077
	mount --bind "$1" /tmp || exit
	cd /tmp || exit
	test "$$" -eq 1 && test "$(ip -o link show | wc -l)" -eq 1 &&
	  test -z "$(ip route show)" && test -z "$(ip -6 route show)" || exit
	export HOME=/tmp/home XDG_RUNTIME_DIR=/tmp/run HERDR_APP_HOME=/tmp/desktop
	export XDG_CONFIG_HOME=/tmp/config XDG_STATE_HOME=/tmp/state
	export XDG_CACHE_HOME=/tmp/cache XDG_DATA_HOME=/tmp/data TMPDIR=/tmp
	export HC_SESSION=l01-placement HC_SOCKET=/tmp/run/l01.sock
	export HERDR_APP_NO_UPDATE=1 HERDR_TELEMETRY=0 DO_NOT_TRACK=1
	export LIBGL_ALWAYS_SOFTWARE=1
	mkdir "$HOME" "$XDG_RUNTIME_DIR" "$HERDR_APP_HOME" "$XDG_CONFIG_HOME" \
	  "$XDG_STATE_HOME" "$XDG_CACHE_HOME" "$XDG_DATA_HOME"
	test ! -e "$HC_SOCKET" && test ! -e "$HERDR_APP_HOME/herdr-app.sock" || exit
	hc --version
	herdr-app --version
	hc server start
	test -S "$HC_SOCKET" || exit
	Xvfb -displayfd 3 -screen 0 1280x800x24 -nolisten tcp -ac \
	  3>/tmp/display >/tmp/xvfb.log 2>&1 &
	xvfb_pid=$!
   ```

3. Wait for `/tmp/display` to contain a display number. Set `DISPLAY=":$(</tmp/display)"` and export it. Start each desktop window with `herdr-app >/tmp/desktop.log 2>&1 &` and record `desktop_pid=$!`. Wait for `herdr-app status` to succeed. Use `herdr-app do app.quit` and `wait "$desktop_pid"` to close the window. Check that `herdr-app status` fails after the process exits.

## Check the terminal and layout

Send newline-delimited JSON-RPC to the private Unix socket. Use this helper in the inner shell:

```bash
rpc() {
	python3 -B - "$1" "$2" <<'PY'
import json, os, socket, sys
method, params = sys.argv[1:]
assert method in {"doc.get", "terminal.get", "terminal.list"}
with socket.socket(socket.AF_UNIX) as sock:
    sock.settimeout(3)
    sock.connect(os.environ["HC_SOCKET"])
    request = dict(jsonrpc="2.0", id=1, method=method, params=json.loads(params))
    sock.sendall((json.dumps(request) + "\n").encode())
    print(json.dumps(json.loads(sock.makefile().readline())["result"], sort_keys=True))
PY
}
doc() { rpc doc.get '{"name":"herdr-app"}'; }
```

1. Check that `rpc terminal.list '{}'` returns empty `terminals` and `machines` arrays before you create the Space. Open Herdr App and run the following commands. Save the returned `space` and `terminal` IDs. Poll `doc` until `.value.spaces[]` contains the ID, the name `L01-Existing`, and the original terminal pane.

   ```bash
	herdr-app do space.new --name L01-Existing --folder /tmp/home \
	  --argv '["/bin/sh"]' > /tmp/space.json
	space=$(jq -er .space /tmp/space.json)
	original=$(jq -er .terminal /tmp/space.json)
   ```

2. Close Herdr App and leave Core running. Check that `rpc terminal.get "$(jq -nc --arg t "$original" '{terminal:$t}')"` reports the original terminal as `live`. Take a document baseline, then run a labeled shell without `herdr.tab`.

   ```bash
	doc > /tmp/closed-before.json
	hc run --bg --no-parent --name l01-headless --cwd /tmp/home \
	  --label "herdr.space=$space" /bin/sh
	rpc terminal.get '{"terminal":"l01-headless"}'
	for attempt in {1..8}; do
	  sleep .25
	  doc > /tmp/closed-after.json
	  cmp /tmp/closed-before.json /tmp/closed-after.json || exit
	done
   ```

   Check that `terminal.get` returns `state: "live"` and the Space label, with no tab label. Record its `address`. All eight comparisons must match both the version and the full document value.

3. Reopen Herdr App. Poll the document for the Space's name, tab IDs, and terminal addresses. Use the same check after the rename. Expect one new tab with the recorded address. Check that `herdr-app ls` also lists the address.

   ```bash
	doc | jq -e --arg s "$space" '.value.spaces[] | select(.id == $s) |
	  {name, tabs: [.tabs[] | {id, terminals: [.root | .. | objects |
	  .content?.terminal? // empty]}]}'
   ```

4. Rename the Space, then start another labeled shell without waiting for the rename to appear in `doc`.

   ```bash
	herdr-app do space.rename --id "$space" --name L01-Desktop-Renamed
	hc run --bg --no-parent --name l01-near-edit --cwd /tmp/home \
	  --label "herdr.space=$space" /bin/sh
	rpc terminal.get '{"terminal":"l01-near-edit"}'
   ```

   Poll `doc` until the original Space ID has the new name and three tabs. Check that each of the three terminal addresses occurs once in the pane trees and that `herdr-app ls` lists the second labeled terminal.

5. Close Herdr App. End the three disposable terminals by address with `hc kill`. Run `hc server stop` and check that `$HC_SOCKET` is gone. Stop Xvfb with `kill "$xvfb_pid"` and wait for it to exit. Exit the namespace. In the original shell, remove `"$scratch"` and check that the directory is gone.

## Result

The live run used Herdr App 0.1.21 and Core 0.1.23. With no desktop process, Core reported `t2` as live and labeled. The document stayed at version `1` with the same value in all eight reads over about two seconds. After the desktop reopened, version `2` contained one pane for `t2` in a new tab in the existing Space.

The rename and second launch left version `4` with the name `L01-Desktop-Renamed` and three tabs. The tabs held `t1`, `t2`, and `t3` once each. `herdr-app ls` listed each adopted terminal after its placement. The probe stopped Core, verified that the Core socket and both desktop and Xvfb processes were gone, and removed the scratch directory.

The rename was a nearby edit, not a forced concurrent write or conflict test. The probe did not call `doc.set` directly and does not establish safe concurrent layout creation. It tested adoption by Herdr App, not an Android placement control or placement into an existing tab.
