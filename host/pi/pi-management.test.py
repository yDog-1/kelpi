"""Linux integration checks: two isolated SSH endpoints and a controlled asset source."""

import hashlib
import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile
import unittest

HELPER = Path(__file__).resolve().parents[2] / 'app/src/main/assets/pi-management.py'
BASE = {'identity': 'kelpi-streamlocal-v1', 'prompt-v4': 'prompt-v4', 'status': 'settlement-v4'}
FULL = {**BASE, 'history-v1': 'branch-page-v1'}
MARKER = b'user.kelpi.pi-release'


def payload(schemas):
    return ('const capabilities = ' + json.dumps(schemas, indent=2) + ';\n').encode()


class ManagementTest(unittest.TestCase):
    def setUp(self):
        if os.geteuid() == 0:
            self.skipTest('management requires an unprivileged account')
        self.temp = tempfile.TemporaryDirectory(dir=Path.home())
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.client_key = self.key('client')
        self.sshd = shutil.which('sshd')
        if self.sshd is None:
            self.fail('OpenSSH sshd must be on PATH')
        self.hosts = [self.endpoint(name) for name in ('a', 'b')]
        self.known = self.root / 'known_hosts'
        self.known.write_text(''.join(f'{name} {key}\n' for name, _, _, key in self.hosts))

    def key(self, name):
        key = self.root / name
        subprocess.run(['ssh-keygen', '-q', '-t', 'ed25519', '-N', '', '-f', key], check=True)
        return key

    def endpoint(self, name):
        key = self.key('key-' + name)
        home = self.root / name
        home.mkdir(mode=0o700)
        os.mkfifo(home / 'continue', 0o600)
        config = home / 'sshd.conf'
        config.write_text(f'HostKey {key}\nAuthorizedKeysFile {self.client_key}.pub\n'
                          'PasswordAuthentication no\nKbdInteractiveAuthentication no\nUsePAM no\n'
                          'AllowAgentForwarding no\nAllowTcpForwarding no\n')
        return name, home, config, key.with_suffix('.pub').read_text().strip()

    def bridge(self, host):
        return self.hosts[host][1] / 'kelpi-bridge.ts'

    def seed(self, host=0, schemas=BASE, tag='v1.0.0', managed=True):
        bridge = self.bridge(host)
        bridge.write_bytes(payload(schemas))
        bridge.chmod(0o600)
        if managed:
            digest = hashlib.sha256(bridge.read_bytes()).hexdigest()
            os.setxattr(bridge, MARKER, f'{tag}:{digest}'.encode())
        return bridge.stat().st_ino

    def start(self, host=0, tag='v2.0.0', write=True, source=FULL, block=False,
              wrong_pin=False, directory=None, offered=FULL, at_commit=False):
        name, home, config, _ = self.hosts[host]
        path = directory or home
        # Only the fixture replaces the downloader. The host runs the production transaction,
        # including capability, filesystem, hash, locking and disconnect checks.
        script = HELPER.read_text().replace("if __name__ == '__main__':\n    main()", '') + f'''
from pathlib import Path

def gate_at(stage):
    gate = os.open({str(home / 'continue')!r}, os.O_RDWR | os.O_NONBLOCK)
    try:
        print(stage, flush=True)
        ready, _, _ = select.select([gate, sys.stdin.buffer], [], [], 10)
        connected()
        if gate not in ready:
            raise Refused('failed')
        os.read(gate, 1)
    finally:
        os.close(gate)

def fixture_download(url, target):
    with Path({str(home / 'requests')!r}).open('a') as log:
        log.write(url + '\\n')
    if {block!r}:
        gate_at('fetching')
    target.write({payload(source)!r})

real_link = os.link

def fixture_link(*args, **kwargs):
    if {at_commit!r}:
        gate_at('committing')
    return real_link(*args, **kwargs)

download = fixture_download
os.link = fixture_link
main()
'''
        _, _, _, wrong = self.hosts[1 - host]
        pins = self.known
        if wrong_pin:
            pins = self.root / 'wrong_known_hosts'
            pins.write_text(f'{name} {wrong}\n')
        ssh = [
            'ssh', '-F', '/dev/null', '-o', 'BatchMode=yes', '-o', 'IdentitiesOnly=yes',
            '-o', 'ForwardAgent=no', '-o', 'StrictHostKeyChecking=yes',
            '-o', f'UserKnownHostsFile={pins}', '-o', 'GlobalKnownHostsFile=/dev/null',
            '-o', 'ProxyCommand=' + shlex.join([self.sshd, '-i', '-f', str(config)]),
            '-i', str(self.client_key), name, shlex.join(['python3', '-I', '-c', script]),
        ]
        process = subprocess.Popen(ssh, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.addCleanup(self.cleanup_process, process)
        request = dict(directory=str(path), url=f'https://github.com/yDog-1/kelpi/releases/download/{tag}/kelpi-bridge-{tag}.ts',
                       sha256=hashlib.sha256(payload(FULL)).hexdigest(), capabilities=offered,
                       required=FULL, write=write)
        if not wrong_pin:
            process.stdin.write(json.dumps(request).encode() + b'\n')
            process.stdin.flush()
        return process

    @staticmethod
    def cleanup_process(process):
        if process.poll() is None:
            process.kill()
        process.communicate(timeout=5)

    def line(self, process, expected):
        # Nondestructive read: keep stdin open as the SSH transaction lease.
        import select
        self.assertTrue(select.select([process.stdout], [], [], 15)[0], 'SSH result timed out')
        actual = process.stdout.readline().decode().strip()
        if not actual:
            self.fail(process.stderr.read().decode())
        self.assertEqual(actual, expected)

    def resume_fetch(self, host=0):
        fd = os.open(self.hosts[host][1] / 'continue', os.O_WRONLY | os.O_NONBLOCK)
        with os.fdopen(fd, 'wb') as gate:
            gate.write(b'x')

    def downloads(self, host=0):
        log = self.hosts[host][1] / 'requests'
        return len(log.read_text().splitlines()) if log.exists() else 0

    def test_compatible_same_and_different_release_and_unmanaged_other_host(self):
        first = self.seed(schemas=FULL)
        second = self.seed(host=1, managed=False)
        self.line(self.start(tag='v1.0.0'), 'compatible')
        self.line(self.start(), 'compatible')
        self.line(self.start(host=1), 'external')
        self.assertEqual((self.downloads(), self.downloads(host=1)), (0, 0))
        self.assertEqual((self.bridge(0).stat().st_ino, self.bridge(1).stat().st_ino), (first, second))

    def test_interruption_and_hash_mismatch_never_publish_staged_file(self):
        old = self.seed(host=1)
        proc = self.start(block=True)
        self.line(proc, 'fetching')
        proc.stdin.close()  # SSH sends EOF on the command channel.
        self.line(proc, 'failed')
        self.line(self.start(source=BASE), 'failed')
        self.assertFalse(self.bridge(0).exists())
        self.assertEqual(self.bridge(1).stat().st_ino, old)
        self.assertEqual(self.bridge(1).read_bytes(), payload(BASE))
        self.assertEqual(list(self.bridge(0).parent.glob('*.tmp')), [])

    def test_duplicate_attempts_download_and_publish_once(self):
        proc = self.start(block=True)
        self.line(proc, 'fetching')
        self.line(self.start(), 'conflict')
        self.resume_fetch()
        self.line(proc, 'installed')
        first = self.bridge(0).stat().st_ino
        self.line(self.start(), 'compatible')
        self.assertEqual(self.downloads(), 1)
        self.assertEqual(self.bridge(0).stat().st_ino, first)
        self.assertEqual(self.bridge(0).read_bytes(), payload(FULL))

    def test_existing_managed_file_cannot_be_conditionally_replaced(self):
        first = self.seed()
        self.line(self.start(offered=BASE), 'insufficient')
        self.line(self.start(), 'update-unavailable')
        self.assertEqual(self.downloads(), 0)
        self.assertEqual(self.bridge(0).stat().st_ino, first)
        self.assertEqual(self.bridge(0).read_bytes(), payload(BASE))
        self.assertTrue(os.getxattr(self.bridge(0), MARKER).startswith(b'v1.0.0:'))

    def test_unmanaged_install_at_commit_wins(self):
        other = self.seed(host=1)
        proc = self.start(at_commit=True)
        self.line(proc, 'committing')
        manual = self.seed(managed=False)
        self.resume_fetch()
        self.line(proc, 'conflict')
        self.assertEqual(self.bridge(0).stat().st_ino, manual)
        self.assertEqual(self.bridge(0).read_bytes(), payload(BASE))
        self.assertNotIn(MARKER.decode(), os.listxattr(self.bridge(0)))
        self.assertEqual(self.bridge(1).stat().st_ino, other)
        self.assertEqual(list(self.bridge(0).parent.glob('*.tmp')), [])

    def test_new_install_refusals_and_wrong_pin(self):
        self.line(self.start(write=False), 'missing')
        self.line(self.start(), 'installed')
        first = self.seed(host=1, tag='v3.0.0')
        self.line(self.start(host=1), 'conflict')
        self.assertEqual(self.bridge(1).stat().st_ino, first)
        self.seed(host=1)
        self.bridge(1).write_bytes(b'modified')
        self.line(self.start(host=1), 'external')
        self.bridge(1).unlink()
        self.bridge(1).symlink_to(self.bridge(0))
        self.line(self.start(host=1), 'external')
        symlink = self.hosts[1][1] / 'elsewhere'
        symlink.symlink_to(self.bridge(0).parent)
        self.line(self.start(host=1, directory=symlink), 'unknown')
        _, error = self.start(host=1, wrong_pin=True).communicate(timeout=15)
        self.assertIn(b'Host key verification failed', error)
        self.assertEqual(self.downloads(host=1), 0)
        self.assertEqual(self.bridge(0).read_bytes(), payload(FULL))
        self.assertTrue(self.bridge(1).is_symlink())


if __name__ == '__main__':
    unittest.main()
