#!/usr/bin/env python3
"""Exercise replay boundary failures without starting ADB or an emulator."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile

replay = Path(__file__).with_name('replay.sh').resolve()
with tempfile.TemporaryDirectory(prefix='n02-guards-') as temp:
    root = Path(temp)
    bin_dir = root / 'bin'
    sdk = root / 'sdk'
    bin_dir.mkdir()
    (sdk / 'platform-tools').mkdir(parents=True)

    def executable(path, text):
        path.write_text('#!/usr/bin/env bash\n' + text, encoding='utf-8')
        path.chmod(0o755)

    executable(bin_dir / 'readlink', 'echo private-namespace\n')
    executable(bin_dir / 'ip', 'exit 0\n')
    executable(bin_dir / 'python3', 'exit 0\n')
    executable(bin_dir / 'sha256sum', 'echo "fixture checksum"\n')
    executable(bin_dir / 'awk', '''
count=0
[[ ! -f $TEST_ROOT/ss-count ]] || read -r count < "$TEST_ROOT/ss-count"
if [[ $CASE == *cleanup-scan && $count -ge 3 ]]; then exit 44; fi
exec "$REAL_AWK" "$@"
''')
    executable(bin_dir / 'ss', '''
count=0
[[ ! -f $TEST_ROOT/ss-count ]] || read -r count < "$TEST_ROOT/ss-count"
count=$((count+1)); echo "$count" > "$TEST_ROOT/ss-count"
if [[ $CASE == startup-ss || ( $CASE == *cleanup-ss && $count -ge 3 ) ]]; then exit 42; fi
if [[ $CASE == *listener && $count -ge 3 ]]; then
    awk 'BEGIN { print "LISTEN 0 4 127.0.0.1:20738 0.0.0.0:*"; for (i=0; i<50000; i++) print "LISTEN 0 4 127.0.0.1:30000 0.0.0.0:*" }'
elif [[ $count -le 2 ]]; then echo 'LISTEN 0 4 127.0.0.1:20738 0.0.0.0:*'; fi
''')
    executable(sdk / 'platform-tools' / 'adb', '''
if [[ $1 == -L ]]; then exec sleep 60; fi
case " $* " in
  *' devices '*)
    if [[ $CASE == devices* ]]; then exit 41; fi
    if [[ -f $TEST_ROOT/emulator-started ]]; then printf 'List of devices attached\\nemulator-5690 device\\n'; else printf 'List of devices attached\\n'; fi ;;
  *' shell getprop sys.boot_completed '*) echo 1 ;;
  *' emu avd name '*) printf 'n02private\\nOK\\n' ;;
  *' shell getprop ro.build.version.sdk '*) echo 36 ;;
  *' shell getprop ro.kernel.qemu '*) echo 1 ;;
  *' shell pm list packages '*) if [[ $CASE == packages ]]; then exit 43; fi ;;
  *' install '*) touch "$TEST_ROOT/installed" ;;
  *' logcat -d '*) echo 'N02Probe: DONE' ;;
esac
''')
    executable(root / 'emulator', 'touch "$TEST_ROOT/emulator-started"\nexec sleep 60\n')

    expected_codes = {
        'startup-ss': 42, 'devices': 41, 'packages': 43, 'cleanup-ss': 1,
        'devices-cleanup-ss': 41, 'listener': 1, 'devices-listener': 41,
        'cleanup-scan': 1, 'devices-cleanup-scan': 41,
    }
    for case in (sys.argv[1:] or expected_codes):
        state = root / case
        state.mkdir()
        env = os.environ.copy()
        env.update(PATH=f'{bin_dir}:{env["PATH"]}', ANDROID_HOME=str(sdk),
                   N02_EMULATOR=str(root / 'emulator'), N02_SYSTEM_IMAGE=str(root / 'image'),
                   N02_IN_NAMESPACE='1', N02_HOST_NETNS='host-namespace',
                   TEST_ROOT=str(state), CASE=case,
                   REAL_AWK=subprocess.check_output(['which', 'awk'], text=True).strip())
        result = subprocess.run([str(replay), str(state / 'output')], env=env,
                                text=True, capture_output=True, timeout=15)
        if result.returncode != expected_codes[case]:
            raise SystemExit(f'{case}: expected exit {expected_codes[case]}, got {result.returncode}\n{result.stderr}')
        if (case.startswith('devices') or case == 'startup-ss') and (state / 'emulator-started').exists():
            raise SystemExit('devices: replay started emulator after failed device query')
        if case == 'packages' and (state / 'installed').exists():
            raise SystemExit('packages: replay installed after failed package query')
        if case.endswith(('cleanup-ss', 'cleanup-scan', 'listener')) and 'Cleanup listener check=0' in result.stdout:
            raise SystemExit(f'{case}: replay reported a clean listener check after failure')
        print(f'PASS {case}: exit={result.returncode}')
