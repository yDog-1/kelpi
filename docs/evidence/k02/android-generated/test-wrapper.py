#!/usr/bin/env python3
"""Exercise private ADB ownership without an Android SDK or device."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

wrapper = Path(__file__).with_name("emulator-shell.sh")
bash = shutil.which("bash")
python = shutil.which("python3")

with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    tools = root / "bin"
    tools.mkdir()
    for name in ("dirname", "realpath", "timeout", "awk", "grep", "sleep", "python3"):
        (tools / name).symlink_to(shutil.which(name))
    sdk = root / "sdk"
    (sdk / "platform-tools").mkdir(parents=True)
    (sdk / "emulator").mkdir()
    adb = sdk / "platform-tools/adb"
    adb.write_text(f'''#!{python}
import os, sys, time
from pathlib import Path
root = Path(os.environ["TEST_ROOT"])
with (root / "calls").open("a") as f: f.write(" ".join(sys.argv[1:]) + "\\n")
if "nodaemon" in sys.argv:
    (root / "pid").write_text(str(os.getpid()))
    while True: time.sleep(1)
if "devices" in sys.argv: print("List of devices attached\\nemulator-22270 device")
elif "getprop" in sys.argv: print("1")
''')
    adb.chmod(0o755)
    emulator = sdk / "emulator/emulator"
    emulator.write_text(f"#!{bash}\nsleep 30\n")
    emulator.chmod(0o755)
    ss = tools / "ss"
    env = {**os.environ, "PATH": str(tools), "ANDROID_HOME": str(sdk), "TEST_ROOT": str(root)}
    for case in ("missing", "failing", "occupied", "inspection-fails-after-start", "race", "success"):
        for name in ("calls", "pid", "ran"):
            (root / name).unlink(missing_ok=True)
        ss.unlink(missing_ok=True)
        if case != "missing":
            ss.write_text(f'''#!{python}
import os, sys
from pathlib import Path
root = Path(os.environ["TEST_ROOT"])
case = os.environ["CASE"]
if case == "failing" or (case == "inspection-fails-after-start" and "-ltnpH" in sys.argv): sys.exit(1)
if case == "occupied" or (case == "race" and "-ltnpH" in sys.argv):
    print('LISTEN 0 128 127.0.0.1:22268 0.0.0.0:* users:(("other",pid=999999,fd=3))')
elif case == "success" and "-ltnpH" in sys.argv and (root / "pid").exists():
    print('LISTEN 0 128 127.0.0.1:22268 0.0.0.0:* users:(("adb",pid=' + (root / "pid").read_text() + ',fd=3))')
''')
            ss.chmod(0o755)
        result = subprocess.run([bash, str(wrapper), bash, "-c", f"echo yes > '{root / 'ran'}'"],
                                env={**env, "CASE": case}, capture_output=True, timeout=90)
        calls = (root / "calls").read_text() if (root / "calls").exists() else ""
        if case == "success":
            assert result.returncode == 0, result.stderr.decode()
            assert (root / "ran").exists()
            assert "wait-for-device" in calls
        else:
            assert result.returncode != 0, case
            assert not (root / "ran").exists(), case
            assert "wait-for-device" not in calls, case
            if case in ("missing", "failing", "occupied"):
                assert not calls, (case, calls)
        assert "kill-server" not in calls, (case, calls)
        if (root / "pid").exists():
            try:
                os.kill(int((root / "pid").read_text()), 0)
            except ProcessLookupError:
                pass
            else:
                raise AssertionError(f"{case}: ADB child survived cleanup")
        print(f"{case}: {'completed' if case == 'success' else 'rejected'} safely")
