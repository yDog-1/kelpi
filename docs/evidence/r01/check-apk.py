#!/usr/bin/env python3
"""Inspect an ordinary Kelpi APK without installing it."""
import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import zipfile
import zlib

PACKAGE = 'jp.ydog.kelpi'
ANDROID = 'http://schemas.android.com/apk/res/android:'
FIXTURE_PACKAGES = ('s05', 's06', 's04view')
FORBIDDEN = tuple(f'Ljp/ydog/kelpi/{name}/'.encode() for name in FIXTURE_PACKAGES)
FIXTURE_CLASS_NAMES = frozenset(f'{PACKAGE}.{name}' for name in (
    'chat.ChatDriverActivity', 'persistence.DraftStoreVerifier', 'session.FakeSessionClient',
    'pi.ImageFixtureClient', 'terminalfixture.TerminalComposerFixtureActivity',
))
FIXTURE_DESCRIPTOR_STEMS = frozenset(f'L{name.replace(".", "/")}'.encode() for name in FIXTURE_CLASS_NAMES)
DEX_MEMBER = re.compile(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex')
PRIVATE_PEM = re.compile(rb'-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----\s*[A-Za-z0-9+/]{32}')
PRODUCT_ABIS = frozenset(('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'))
PRODUCT_NOTICES = {
    'CONNECTBOT-APACHE-2.0.txt': 'apache_sha',
    'CONNECTBOT-MODIFICATIONS.txt': 'modifications_sha',
    'LIBVTERM-MIT.txt': 'mit_sha',
}


def product_pins():
    path = Path(__file__).resolve().parents[3] / 'gradle/terminal-renderer.properties'
    try:
        lines = path.read_text(encoding='ascii').splitlines()
    except (OSError, UnicodeError) as error:
        raise ValueError('cannot read renderer repository pins') from error
    pins = {}
    for line in lines:
        if not line or line.startswith('#'):
            continue
        match = re.fullmatch(r'([a-z_]+)=([A-Za-z0-9.]+)', line)
        if not match or match[1] in pins:
            raise ValueError('malformed or duplicate renderer repository pin')
        pins[match[1]] = match[2]
    for key, length in (('engine', 40), ('patched', 40),
                        *((key, 64) for key in PRODUCT_NOTICES.values())):
        if not re.fullmatch(r'[0-9a-f]{%d}' % length, pins.get(key, '')):
            raise ValueError(f'missing or malformed renderer repository pin: {key}')
    return pins


def check_product_renderer(apk, names, publication, errors):
    pins = product_pins()
    try:
        receipt = (publication / '.kelpi-terminal-pin').read_bytes()
        aar_bytes = (publication / 'termlib.aar').read_bytes()
    except OSError as error:
        raise ValueError('cannot read release renderer receipt or AAR') from error
    digest = hashlib.sha256(aar_bytes).hexdigest()
    expected = f'{pins["engine"]}\n{pins["patched"]}\nrelease\n{digest}\n'.encode('ascii')
    if receipt != expected:
        raise ValueError('release renderer receipt malformed or does not match pins and AAR SHA-256')

    try:
        with zipfile.ZipFile(BytesIO(aar_bytes)) as aar:
            aar_names = aar.namelist()
            if len(aar_names) != len(set(aar_names)):
                raise ValueError('duplicate release AAR ZIP entries')
            actual = {n for n in aar_names if re.fullmatch(r'jni/[^/]+/libjni_cb_term\.so', n)}
            wanted = {f'jni/{abi}/libjni_cb_term.so' for abi in PRODUCT_ABIS}
            if actual != wanted:
                errors.append(f'release AAR renderer ABI set mismatch: missing={sorted(wanted - actual)}, '
                              f'unexpected={sorted(actual - wanted)}')
            actual_apk = {n for n in names if re.fullmatch(r'lib/[^/]+/libjni_cb_term\.so', n)}
            wanted_apk = {f'lib/{abi}/libjni_cb_term.so' for abi in PRODUCT_ABIS}
            if actual_apk != wanted_apk:
                errors.append(f'APK renderer ABI set mismatch: missing={sorted(wanted_apk - actual_apk)}, '
                              f'unexpected={sorted(actual_apk - wanted_apk)}')
            for abi in sorted(PRODUCT_ABIS):
                apk_name = f'lib/{abi}/libjni_cb_term.so'
                aar_name = f'jni/{abi}/libjni_cb_term.so'
                if apk_name in actual_apk and aar_name in actual and apk.read(apk_name) != aar.read(aar_name):
                    errors.append(f'renderer library bytes mismatch: {abi}')
    except (zipfile.BadZipFile, RuntimeError, OSError, zlib.error) as error:
        raise ValueError('cannot read release renderer AAR ZIP') from error
    for name, key in PRODUCT_NOTICES.items():
        path = 'assets/notices/' + name
        if path not in names or hashlib.sha256(apk.read(path)).hexdigest() != pins[key]:
            errors.append(f'notice missing or hash mismatch: {path}')


def verify_dex(data, name, path, dexdump):
    if len(data) < 0x70 or not re.fullmatch(rb'dex\n(?:03[5789]|040)\0', data[:8]):
        raise ValueError(f'invalid DEX {name}: expected standard DEX version 035 or 037–040')
    if struct.unpack_from('<III', data, 0x20) != (len(data), 0x70, 0x12345678):
        raise ValueError(f'invalid DEX {name}: unexpected file size, header size, or byte order')
    path.write_bytes(data)
    # Keep ART verification enabled. Its diagnostics can contain APK data.
    result = subprocess.run([dexdump, '-c', path], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if result.returncode:
        raise ValueError(f'invalid DEX {name}: dexdump verification failed')


def dex_strings(data):
    size, offset = struct.unpack_from('<II', data, 0x38)
    for i in range(size):
        p = struct.unpack_from('<I', data, offset + 4 * i)[0]
        while data[p] & 128:
            p += 1
        p += 1
        yield data[p:data.index(0, p)]


def dex_classes(data, strings):
    types = struct.unpack_from('<I', data, 0x44)[0]
    size, defs = struct.unpack_from('<II', data, 0x60)
    for i in range(size):
        t = struct.unpack_from('<I', data, defs + 32 * i)[0]
        s = struct.unpack_from('<I', data, types + 4 * t)[0]
        yield strings[s]


def manifest_elements(tree):
    stack = []
    attrs = []
    for line in tree.splitlines():
        content = line.lstrip()
        indent = len(line) - len(content)
        element = re.fullmatch(r'E: (\S+) \(line=\d+\)', content)
        if element or content.startswith('N: '):
            if attrs is not None and stack:
                yield tuple(tag for _, tag in stack), attrs
            while stack and stack[-1][0] >= indent:
                stack.pop()
            attrs = None
            if element:
                stack.append((indent, element[1]))
                attrs = []
        elif attrs is not None and stack and indent > stack[-1][0] and content.startswith('A: '):
            attr = content[3:]
            value = attr.partition('=')[2]
            if value.startswith('"') and not re.fullmatch(r'"[^"\n]*"(?: \(Raw: "[^"\n]*"\))?', value):
                raise ValueError('ambiguous string in AAPT2 manifest dump')
            attrs.append(attr)
        elif content:
            raise ValueError('unrecognized line in AAPT2 manifest dump')
    if stack and attrs is not None:
        yield tuple(tag for _, tag in stack), attrs


def manifest_errors(tree):
    applications = []
    components = {'activity', 'activity-alias', 'service', 'receiver', 'provider'}
    application = ('manifest', 'application')
    prefixes = tuple(f'{PACKAGE}.{name}.' for name in FIXTURE_PACKAGES)
    for path, attrs in manifest_elements(tree):
        if path == ('manifest', 'instrumentation'):
            yield 'instrumentation present'
        if path == application:
            applications.append([a for a in attrs if a.startswith(ANDROID + 'allowBackup(')])
        elif len(path) != 3 or path[:2] != application or path[-1] not in components:
            continue
        keys = {ANDROID + 'name(0x01010003)'}
        if path[-1] == 'activity-alias':
            keys.add(ANDROID + 'targetActivity(0x01010202)')
        for attr in attrs:
            key, _, value = attr.partition('=')
            if key not in keys:
                continue
            name = re.fullmatch(r'"([^"]+)"(?: \(Raw: ".*"\))?', value)
            if not name:
                yield 'manifest component name is not a literal class name'
                continue
            cls = name[1]
            if cls.startswith('.'):
                cls = PACKAGE + cls
            elif '.' not in cls:
                cls = f'{PACKAGE}.{cls}'
            if cls.startswith(prefixes) or cls.partition('$')[0] in FIXTURE_CLASS_NAMES:
                yield 'fixture component in manifest'
    if applications != [[ANDROID + 'allowBackup(0x01010280)=false']]:
        yield 'manifest allowBackup is not explicitly false'


def run(aapt, *args):
    return subprocess.check_output([aapt, 'dump', *args], text=True)


def check(args):
    badging = run(args.aapt2, 'badging', args.apk)
    package = re.findall(r"^package: name='([^']+)'", badging, re.M)
    launchers = re.findall(r"^launchable-activity: name='([^']+)'", badging, re.M)
    errors = []
    if package != [PACKAGE]:
        errors.append(f'package: {package}')
    if launchers != [PACKAGE + '.MainActivity']:
        errors.append(f'launchers: {launchers}')
    manifest = run(args.aapt2, 'xmltree', args.apk, '--file', 'AndroidManifest.xml')
    errors.extend(manifest_errors(manifest))
    markers = [marker.encode() for marker in args.forbid_literal]
    dexdump = Path(args.aapt2).with_name('dexdump')
    with zipfile.ZipFile(args.apk) as apk, TemporaryDirectory(prefix='kelpi-check-apk-') as tmp:
        names = apk.namelist()
        if len(names) != len(set(names)):
            raise ValueError('duplicate ZIP entries')
        if 'classes.dex' not in names:
            errors.append('missing classes.dex')
        for info in apk.infolist():
            name = info.filename
            data = apk.read(info)
            if len(data) != info.file_size:
                raise ValueError(f'ZIP member size mismatch: {name}')
            if DEX_MEMBER.fullmatch(name):
                verify_dex(data, name, Path(tmp) / 'input.dex', dexdump)
                strings = list(dex_strings(data))
                fixture = next((cls for cls in dex_classes(data, strings)
                                if cls[:-1].partition(b'$')[0] in FIXTURE_DESCRIPTOR_STEMS
                                or (args.release and cls.startswith(FORBIDDEN))), None)
                if fixture is not None:
                    errors.append(f'fixture class: {fixture[1:-1].decode(errors="replace")} in {name}')
                if b's05-client-key' in strings:
                    errors.append(f'fixture key filename in {name}')
                values = strings
            else:
                values = (data,)
            if any(marker in value for value in values for marker in markers):
                errors.append(f'forbidden literal in {name}')
            if any(PRIVATE_PEM.search(value) for value in values):
                errors.append(f'embedded private key material in {name}')
            if re.search(r'(^|/)(?:s05|s06|s04view|probe|verifier)(?:/|\.)', name, re.I):
                errors.append(f'fixture entry: {name}')
        if args.product_renderer is not None:
            check_product_renderer(apk, names, args.product_renderer, errors)
        if args.renderer:
            expected = json.loads(Path(args.renderer).read_text())
            if not expected['abis'] or not expected['notices']:
                raise ValueError('renderer expectations must contain ABIs and notice hashes')
            actual = {n for n in names if re.fullmatch(r'lib/[^/]+/libjni_cb_term\.so', n)}
            wanted = {f'lib/{abi}/libjni_cb_term.so' for abi in expected['abis']}
            if actual != wanted:
                errors.append(f'renderer libraries: {sorted(actual)} expected {sorted(wanted)}')
            for name, digest in expected['notices'].items():
                path = 'assets/notices/' + name
                if path not in names or hashlib.sha256(apk.read(path)).hexdigest() != digest:
                    errors.append(f'notice missing or hash mismatch: {path}')
    if errors:
        raise ValueError('\n'.join(errors))
    print(f'PASS {args.apk} sha256={hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk')
    parser.add_argument('--aapt2', default='aapt2', help='build-tools aapt2; also uses dexdump beside it or on PATH')
    parser.add_argument('--release', action='store_true', help='also reject fixture package class definitions')
    renderer = parser.add_mutually_exclusive_group()
    renderer.add_argument('--renderer', help='JSON with abis list and notices filename-to-SHA256 map')
    renderer.add_argument('--product-renderer', type=Path, help='release renderer publication directory')
    parser.add_argument('--forbid-literal', action='append', default=[], help='known synthetic marker in DEX strings or other ZIP member bytes')
    args = parser.parse_args()
    try:
        check(args)
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError, zipfile.BadZipFile, struct.error, IndexError, RuntimeError, zlib.error) as error:
        print(f'FAIL {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
