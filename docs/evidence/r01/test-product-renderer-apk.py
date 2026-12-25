#!/usr/bin/env python3
"""Exercise product renderer APK checks against a real APK and scratch mutations."""
import argparse
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import zipfile


ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')
LIBRARY = 'libjni_cb_term.so'
NOTICES = ('CONNECTBOT-APACHE-2.0.txt', 'CONNECTBOT-MODIFICATIONS.txt', 'LIBVTERM-MIT.txt')


def rewrite_apk(source, target, remove=(), replace=None, add=None):
    replace = replace or {}
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(target, 'w') as output:
        for entry in original.infolist():
            if entry.filename not in remove:
                data = replace.get(entry.filename)
                output.writestr(entry, original.read(entry) if data is None else data)
        for name, data in (add or {}).items():
            output.writestr(name, data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    parser.add_argument('--product-renderer', required=True, type=Path)
    parser.add_argument('--aapt2', required=True)
    args = parser.parse_args()
    checker = Path(__file__).with_name('check-apk.py')
    command = [sys.executable, str(checker), '--aapt2', args.aapt2]
    failures = []

    def expect(label, apk, publication, diagnostic=None, extra=(), failure_code=1):
        result = subprocess.run(command + ['--product-renderer', str(publication), *extra, str(apk)],
                                capture_output=True, text=True)
        output = result.stdout + result.stderr
        ok = result.returncode == 0 if diagnostic is None else (
            result.returncode == failure_code and re.search(diagnostic, output, re.IGNORECASE))
        if not ok:
            failures.append(label)
            print(f'FAIL {label}: exit {result.returncode}: {output.strip()}')
        else:
            print(f'PASS {label}')
        return bool(ok)

    # A broken artifact or invocation must not make the negative controls pass.
    if not expect('unchanged product renderer APK', args.apk, args.product_renderer):
        sys.exit('Baseline failed; negative controls not run')

    with zipfile.ZipFile(args.apk) as original:
        names = set(original.namelist())
        libraries = [f'lib/{abi}/{LIBRARY}' for abi in ABIS]
        notices = [f'assets/notices/{name}' for name in NOTICES]
        missing = set(libraries + notices) - names
        if missing:
            sys.exit(f'Baseline APK lacks test inputs: {sorted(missing)}')
        native = original.read(libraries[0])
        notice_bytes = {name: original.read(name) for name in notices}

    with TemporaryDirectory(prefix='kelpi-product-renderer-test-') as tmp:
        root = Path(tmp)
        apk = root / 'control.apk'
        cases = (
            ('all renderer libraries omitted', {'remove': libraries}, r'renderer ABI set mismatch'),
            ('one ABI omitted', {'remove': [libraries[0]]}, r'renderer ABI set mismatch'),
            ('native bytes substituted', {'replace': {libraries[0]: b'not the published native library'}},
             r'renderer library bytes mismatch: arm64-v8a'),
            ('unexpected renderer ABI', {'add': {f'lib/unexpected-abi/{LIBRARY}': native}},
             r'renderer ABI set mismatch'),
        )
        for label, changes, diagnostic in cases:
            rewrite_apk(args.apk, apk, **changes)
            expect(label, apk, args.product_renderer, diagnostic)
        for name in notices:
            rewrite_apk(args.apk, apk, replace={name: notice_bytes[name] + b'\nmodified\n'})
            expect(f'altered notice {Path(name).name}', apk, args.product_renderer,
                   r'notice missing or hash mismatch: .*' + re.escape(Path(name).name))

        publication = root / 'publication'
        shutil.copytree(args.product_renderer, publication)
        receipt = publication / '.kelpi-terminal-pin'
        original_receipt = receipt.read_bytes()
        receipt.write_bytes(b'invalid receipt\n')
        expect('invalid publication receipt', args.apk, publication, r'release renderer receipt malformed')
        lines = original_receipt.splitlines()
        if len(lines) < 4:
            sys.exit('Baseline receipt has no AAR digest to mutate')
        for index, label, value in (
            (0, 'engine', b'0' * 40),
            (1, 'patched source', b'0' * 40),
            (2, 'variant', b'debug'),
            (3, 'AAR digest', b'0' * 64),
        ):
            changed = lines.copy()
            changed[index] = value if lines[index] != value else b'1' * len(value)
            receipt.write_bytes(b'\n'.join(changed) + b'\n')
            expect(f'receipt with mismatched {label}', args.apk, publication,
                   r'release renderer receipt malformed')
        receipt.write_bytes(original_receipt)
        (publication / 'termlib.aar').unlink()
        expect('missing AAR', args.apk, publication, r'cannot read release renderer receipt or AAR')
        expect('missing publication', args.apk, root / 'absent', r'cannot read release renderer receipt or AAR')
        expect('renderer options are exclusive', args.apk, args.product_renderer,
               r'not allowed with|mutually exclusive', extra=['--renderer', str(root / 'unused.json')],
               failure_code=2)

    if failures:
        sys.exit(f'{len(failures)} unexpected results: {", ".join(failures)}')


if __name__ == '__main__':
    main()
