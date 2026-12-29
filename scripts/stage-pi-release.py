"""Stage a tagged release pair locally. No signing, network access or publication."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile


def verify(tag, apk, bridge):
    with ZipFile(apk) as archive:
        if archive.namelist().count("assets/pi-release.json") != 1:
            raise ValueError("Expected exactly one APK Pi metadata asset")
        if any(Path(name).name in {"kelpi-bridge.ts", bridge.name} for name in archive.namelist()):
            raise ValueError("Pi extension must not be bundled in the APK")
        metadata = json.loads(archive.read("assets/pi-release.json"))

    url = f"https://github.com/yDog-1/kelpi/releases/download/{tag}/{bridge.name}"
    if (
        not isinstance(metadata, dict)
        or metadata.keys() != {"url", "sha256", "capabilities"}
        or metadata["url"] != url
    ):
        raise ValueError("APK Pi metadata must point to the exact versioned release asset")
    payload = bridge.read_bytes()
    digest = hashlib.sha256(payload).hexdigest()
    if metadata["sha256"] != digest:
        raise ValueError("Pi asset SHA-256 does not match APK metadata")

    declaration = re.search(rb"^const capabilities = (\{.*?^\});$", payload, re.MULTILINE | re.DOTALL)
    capabilities = json.loads(declaration[1]) if declaration else None
    if (
        not isinstance(capabilities, dict)
        or not capabilities
        or not all(key and isinstance(schema, str) and schema for key, schema in capabilities.items())
        or metadata["capabilities"] != capabilities
    ):
        raise ValueError("Pi asset capabilities do not match APK metadata")
    print(f"Verified {bridge.name} against APK metadata: {digest}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    parser.add_argument("directory", type=Path)
    parser.add_argument("--apk", type=Path, help="stage this unsigned APK and the extension from Git HEAD before verifying")
    args = parser.parse_args()
    if not re.fullmatch(r"v(0|[1-9][0-9]*)(\.(0|[1-9][0-9]*)){2}", args.tag):
        parser.error("expected an exact vMAJOR.MINOR.PATCH tag")

    bridge = args.directory / f"kelpi-bridge-{args.tag}.ts"
    apk = args.directory / "app-release-unsigned.apk"
    if args.apk is not None:
        args.directory.mkdir()
        root = Path(__file__).resolve().parents[1]
        bridge.write_bytes(subprocess.check_output(["git", "show", "HEAD:host/pi/kelpi-bridge.ts"], cwd=root))
        shutil.copyfile(args.apk, apk)
    try:
        verify(args.tag, apk, bridge)
    except ValueError as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
