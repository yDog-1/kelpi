"""Run unprivileged on Linux: python3 replay.py /absolute/path/to/app-debug.apk

Export W01_{NIXPKGS,CORE,HERDR,PI,PYTHON,XVFB,MESA,EMULATOR,IMAGE}
as in ../../w01/stale-send/README.md and set
ANDROID_HOME=${W01_IMAGE%/system-images/*}. Use the archived API 36
image and foreground APK. No device, server or key input is accepted.
"""

import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
W01 = HERE.parents[1] / 'w01/stale-send'
APK_SHA256 = '8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf'


def replace_once(source, original, replacement):
    if source.count(original) != 1:
        raise RuntimeError(f'Unexpected W01 source: {original}')
    return source.replace(original, replacement)


def main():
    if len(sys.argv) != 2 or os.geteuid() == 0:
        sys.exit(__doc__)
    apk = Path(sys.argv[1]).resolve(strict=True)
    model = replace_once((W01 / 'model.py').read_text(),
                         r'w01(?:control|stale)\d+', r'(?:w01control\d+|kelpi[a-z]+)')
    lease, marker, _ = (W01 / 'replay.sh').read_text().partition("printf 'command=")
    if not marker:
        raise RuntimeError('Missing W01 authorization step')
    lease = replace_once(lease, '  cp "$src"/{replay.sh,guest.nix,ui.py,vm-quit.py} .',
                         '''  cp "$src"/{replay.sh,check.py} .
  src="$W01_SOURCE"
  cp "$src"/{guest.nix,ui.py,vm-quit.py} .''')
    lease = replace_once(lease, '  cp "$src"/{fixture.py,model.py} fixture/',
                         '  cp "$src/fixture.py" "$overlay/model.py" fixture/')
    lease = replace_once(lease, '  cd "$scratch"', '  overlay=$src\n  cd "$scratch"')
    with tempfile.TemporaryDirectory(prefix='r01-keyboard-') as tmp:
        overlay = Path(tmp)
        (overlay / 'model.py').write_text(model)
        (overlay / 'check.py').write_bytes((HERE / 'check.py').read_bytes())
        script = overlay / 'replay.sh'
        script.write_text(lease + (HERE / 'driver.sh').read_text())
        env = dict(os.environ, W01_SOURCE=str(W01), W01_APK_SHA256=APK_SHA256)
        sys.exit(subprocess.run(['bash', script, apk], env=env).returncode)


if __name__ == '__main__':
    main()
