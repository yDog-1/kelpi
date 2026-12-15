#!/usr/bin/env python3
"""Check that failed port inspection never invokes ADB."""
import os
import shutil
from pathlib import Path
import subprocess
import tempfile

wrapper = Path(__file__).with_name("emulator-shell.sh")
with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    sdk = root / "sdk"
    (sdk / "platform-tools").mkdir(parents=True)
    marker = root / "adb-called"
    adb = sdk / "platform-tools" / "adb"
    adb.write_text(f"#!{shutil.which('sh')}\n{shutil.which('touch')} '{marker}'\n")
    adb.chmod(0o755)
    tools = root / "bin"
    tools.mkdir()
    (tools / "timeout").symlink_to(shutil.which("timeout"))
    env = {**os.environ, "PATH": str(tools), "ANDROID_HOME": str(sdk), "K02_WORK": str(root)}
    for case in ("missing", "failing"):
        if case == "failing":
            ss = tools / "ss"
            ss.write_text(f"#!{shutil.which('sh')}\nexit 1\n")
            ss.chmod(0o755)
        result = subprocess.run([shutil.which("bash"), str(wrapper), "true"], env=env, capture_output=True, timeout=15)
        assert result.returncode != 0, case
        assert b"Cannot inspect private ports" in result.stderr, (case, result.stderr)
        assert not marker.exists(), case
        print(f"{case} ss: rejected without invoking ADB")
