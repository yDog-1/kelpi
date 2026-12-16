#!/usr/bin/env python3
"""Exercise the APK inspector with real APKs and locally generated controls."""
import argparse
import hashlib
from pathlib import Path
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import zipfile
import zlib


def rebuild(source, target, replace):
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(target, 'w') as copy:
        for name in original.namelist():
            copy.writestr(name, replace.pop(name) if name in replace else original.read(name))
        for name, data in replace.items():
            copy.writestr(name, data)


def mutate_dex(data, offset, value):
    data = bytearray(data)
    data[offset:offset + len(value)] = value
    data[12:32] = hashlib.sha1(data[32:]).digest()
    struct.pack_into('<I', data, 8, zlib.adler32(data[12:]))
    return data


def link_manifest(aapt2, android_jar, root, application_attrs, declarations, tag='application'):
    manifest = root / 'AndroidManifest.xml'
    manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
        xmlns:decoy="urn:synthetic" package="jp.ydog.kelpi">
      <{tag} {application_attrs}>
        <activity android:name=".MainActivity" android:exported="true">
          <intent-filter>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
          </intent-filter>
        </activity>
        {declarations}
      </{tag}>
    </manifest>''')
    linked = root / 'linked.apk'
    subprocess.run([aapt2, 'link', '-I', android_jar, '--manifest', manifest, '-o', linked], check=True)
    with zipfile.ZipFile(linked) as apk:
        return apk.read('AndroidManifest.xml')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--aapt2', default='aapt2')
    parser.add_argument('--android-jar', required=True)
    parser.add_argument('debug')
    parser.add_argument('release')
    parser.add_argument('fixture')
    args = parser.parse_args()
    command = [sys.executable, str(Path(__file__).with_name('check-apk.py')), '--aapt2', args.aapt2]
    failures = []

    def expect(label, apk, release=False, reason=None):
        flags = ['--release'] if release else []
        result = subprocess.run(command + flags + [str(apk)], text=True, capture_output=True)
        output = result.stdout + result.stderr
        if result.returncode != int(reason is not None) or (reason and reason not in output):
            failures.append(label)
            print(f'FAIL {label}: unexpected exit {result.returncode}: {output.strip()}')
        else:
            print(f'PASS {label}: {reason or "accepted"}')

    expect('ordinary debug', args.debug)
    expect('ordinary release', args.release, release=True)
    expect('S05 fixture', args.fixture, release=True, reason='fixture class:')
    with TemporaryDirectory(prefix='kelpi-test-apk-') as tmp:
        root = Path(tmp)
        for label, attrs, declarations, reason in (
            ('manifest control', 'android:allowBackup="false"', '', None),
            ('backup on metadata only', '', '<meta-data android:name="decoy" android:allowBackup="false" />',
             'manifest allowBackup is not explicitly false'),
            ('backup true with false decoy', 'android:allowBackup="true"',
             '<meta-data android:name="decoy" android:allowBackup="false" />',
             'manifest allowBackup is not explicitly false'),
            ('backup in wrong namespace', 'decoy:allowBackup="false"', '',
             'manifest allowBackup is not explicitly false'),
            ('relative fixture service', 'android:allowBackup="false"', '<service android:name=".s05.Hidden" />',
             'fixture component in manifest'),
            ('fixture service with local namespace', 'android:allowBackup="false"',
             '<service xmlns:a="http://schemas.android.com/apk/res/android" a:name=".s05.Hidden" />',
             'fixture component in manifest'),
            ('multiline backup decoy', 'android:label="decoy&#10;        A: '
             'http://schemas.android.com/apk/res/android:allowBackup(0x01010280)=false&#10;end"', '',
             'ambiguous string in AAPT2 manifest dump'),
            ('relative fixture alias target', 'android:allowBackup="false"',
             '<activity-alias android:name=".Alias" android:targetActivity=".s06.Hidden" />',
             'fixture component in manifest'),
            ('fixture-looking component', 'android:allowBackup="false"',
             '<activity android:name=".chat.ChatDriverActivityOther$Nested" />', None),
            ('fixture-looking metadata', 'android:allowBackup="false"',
             '<meta-data android:name="jp.ydog.kelpi.s05.decoy" android:value="false" />', None),
        ):
            apk = root / 'manifest.apk'
            manifest = link_manifest(args.aapt2, args.android_jar, root, attrs, declarations)
            rebuild(args.release, apk, {'AndroidManifest.xml': manifest})
            expect(label, apk, release=True, reason=reason)

        for variant, source in (('debug', args.debug), ('release', args.release)):
            for cls, tag in (('chat.ChatDriverActivity', 'activity'),
                             ('persistence.DraftStoreVerifier', 'receiver'),
                             ('persistence.DraftStoreVerifier$FixtureMismatch', 'receiver')):
                for value in ('.' + cls, 'jp.ydog.kelpi.' + cls):
                    manifest = link_manifest(args.aapt2, args.android_jar, root, 'android:allowBackup="false"',
                                             f'<{tag} android:name="{value}" />')
                    apk = root / 'driver-manifest.apk'
                    rebuild(source, apk, {'AndroidManifest.xml': manifest})
                    expect(f'{variant} manifest {value}', apk, release=variant == 'release',
                           reason='fixture component in manifest')
                manifest = link_manifest(args.aapt2, args.android_jar, root, 'android:allowBackup="false"',
                                         f'<activity-alias android:name=".Alias" android:targetActivity=".{cls}" />')
                rebuild(source, apk, {'AndroidManifest.xml': manifest})
                expect(f'{variant} alias target {cls}', apk, release=variant == 'release',
                       reason='fixture component in manifest')

        manifest = link_manifest(args.aapt2, args.android_jar, root, 'android:allowBackup="false"', '',
                                 tag='decoy:application')
        rebuild(args.release, apk, {'AndroidManifest.xml': manifest})
        expect('application in wrong namespace', apk, release=True,
               reason='manifest allowBackup is not explicitly false')

        for variant, source in (('debug', args.debug), ('release', args.release)):
            with zipfile.ZipFile(source) as original:
                dex = original.read('classes.dex')
            string_count, string_ids = struct.unpack_from('<II', dex, 0x38)
            first_string = struct.unpack_from('<I', dex, string_ids)[0]
            for label, offset, value in (
                ('magic', 0, b'bad!'),
                ('unsupported version', 4, b'034'),
                ('file size', 0x20, struct.pack('<I', len(dex) - 4)),
                ('header size', 0x24, b'\0' * 4),
                ('string count', 0x38, b'\0' * 4),
                ('class count', 0x60, b'\0' * 4),
                ('last string pointer', string_ids + 4 * (string_count - 1), b'\xff' * 4),
                ('string UTF-16 size', first_string, b'\x7f'),
            ):
                apk = root / 'tampered.apk'
                rebuild(source, apk, {'classes.dex': mutate_dex(dex, offset, value)})
                expect(f'{variant} {label}', apk, release=variant == 'release', reason='invalid DEX classes.dex')
            apk = root / 'multidex.apk'
            rebuild(source, apk, {'classes10.dex': mutate_dex(dex, 0, b'bad!')})
            expect(f'{variant} classes10 magic', apk, release=variant == 'release', reason='invalid DEX classes10.dex')

        with zipfile.ZipFile(args.fixture) as fixture:
            candidates = [fixture.read(n) for n in fixture.namelist() if n.endswith('.dex')]
        descriptor = b'Ljp/ydog/kelpi/s05/LiveFixtureActivity;\0'
        fixture_dex = next((data for data in candidates if descriptor in data), None)
        if fixture_dex is None:
            sys.exit('S05 APK is missing LiveFixtureActivity')
        apk = root / 'fixture-in-classes10.apk'
        rebuild(args.release, apk, {'classes10.dex': fixture_dex})
        expect('fixture class in classes10', apk, release=True, reason='fixture class:')

        d8 = Path(args.aapt2).with_name('d8')
        for package, classname, forbidden in (
            ('chat', 'ChatDriverActivity', True),
            ('chat', 'ChatDriverActivity$Companion', True),
            ('persistence', 'DraftStoreVerifier', True),
            ('persistence', 'DraftStoreVerifier$FixtureMismatch', True),
            ('session', 'FakeSessionClient', True),
            ('session', 'FakeSessionClient$Outer$Inner', True),
            ('chat', 'ChatDriverActivityOther', False),
            ('chat', 'ChatDriverActivityOther$Nested', False),
            ('persistence', 'DraftStoreVerifierOther', False),
            ('session', 'FakeSessionClientOther', False),
        ):
            java = root / f'{classname}.java'
            java.write_text(f'package jp.ydog.kelpi.{package}; public class {classname} {{}}')
            subprocess.run(['javac', '-d', root, java], check=True)
            classfile = root / 'jp' / 'ydog' / 'kelpi' / package / f'{classname}.class'
            subprocess.run([d8, '--output', root, classfile], check=True)
            dex = (root / 'classes.dex').read_bytes()
            for variant, source in (('debug', args.debug), ('release', args.release)):
                for member in ('classes.dex', 'classes10.dex'):
                    apk = root / 'driver-dex.apk'
                    rebuild(source, apk, {member: dex})
                    reason = f'fixture class: jp/ydog/kelpi/{package}/{classname} in {member}' if forbidden else None
                    expect(f'{variant} {classname} in {member}', apk, release=variant == 'release', reason=reason)

        apk = root / 'private-pem.apk'
        rebuild(args.release, apk, {'res/raw-en/synthetic.txt': b'-----BEGIN PRIVATE KEY-----\n' + b'A' * 40})
        expect('PEM pattern in qualified raw resource', apk, release=True,
               reason='embedded private key material in res/raw-en/synthetic.txt')

        apk = root / 'bad-crc.apk'
        entry = 'unread-by-baseline.bin'
        rebuild(args.release, apk, {})
        with zipfile.ZipFile(apk, 'a') as archive:
            archive.writestr(entry, b'crc control', compress_type=zipfile.ZIP_STORED)
            local_header = archive.getinfo(entry).header_offset
        with apk.open('r+b') as file:
            file.seek(local_header + 30 + len(entry))
            first = file.read(1)
            file.seek(-1, 1)
            file.write(bytes([first[0] ^ 8]))
        expect('corrupted ZIP member outside DEX and resources', apk, release=True, reason=entry)

    if failures:
        sys.exit(f'{len(failures)} unexpected results: {", ".join(failures)}')


if __name__ == '__main__':
    main()
