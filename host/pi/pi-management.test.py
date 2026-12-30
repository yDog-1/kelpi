"""Linux integration checks: two isolated SSH endpoints and a controlled asset source."""

import hashlib
import json
import os
import re
import select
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
LOADER_MARKER = b'user.kelpi.pi-loader-v1'


def payload(schemas):
    return ('const capabilities = ' + json.dumps(schemas, indent=2) + ';\n'
            'import { appendFileSync } from "node:fs";\n'
            'import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";\n'
            'export default function (_pi: ExtensionAPI) {\n'
            '    appendFileSync(process.env.KELPI_TEST_MARKER!, JSON.stringify(capabilities) + "\\n");\n'

            '}\n').encode()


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
        agent = self.root / name
        agent.mkdir(mode=0o700)
        home = agent / 'extensions'
        home.mkdir(mode=0o700)
        os.mkfifo(home / 'continue', 0o600)
        config = agent / 'sshd.conf'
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

    def slot(self, host=0, tag='v2.0.0'):
        return self.bridge(host).parent / f'.kelpi-release-{tag}.slot'

    def start(self, host=0, tag='v2.0.0', action='update', source=FULL, block=False,
              wrong_pin=False, directory=None, offered=FULL, at_commit=False, required=FULL,
              operation='history-v1', raw=None, at_cleanup_check=False, after_cleanup_stat=False):
        name, home, config, _ = self.hosts[host]
        content = raw if raw is not None else payload(source)
        expected = raw if raw is not None else payload(offered)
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
    target.write({content!r})

real_publish = publish

def fixture_publish(*args):
    if {at_commit!r}:
        gate_at('committing')
    return real_publish(*args)

real_directory = directory
directory_opens = 0

def fixture_directory(path):
    global directory_opens
    directory_opens += 1
    if {at_cleanup_check!r} and directory_opens == 2:
        gate_at('checking-cleanup')
    return real_directory(path)

real_stat = os.stat

def fixture_stat(path, *args, **kwargs):
    result = real_stat(path, *args, **kwargs)
    if {after_cleanup_stat!r} and path == BRIDGE and sys._getframe(1).f_code.co_name == '<genexpr>':
        gate_at('after-cleanup-stat')
    return result

download = fixture_download
publish = fixture_publish
directory = fixture_directory
os.stat = fixture_stat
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
                       sha256=hashlib.sha256(expected).hexdigest(), capabilities=offered,
                       operation=operation, required=required, action=action)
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
        self.assertTrue(select.select([process.stdout], [], [], 15)[0], 'SSH result timed out')
        actual = process.stdout.readline().decode().strip()
        if not actual:
            self.fail(process.stderr.read().decode())
        self.assertEqual(actual, expected)

    def resume_fetch(self, host=0, directory=None):
        fd = os.open((directory or self.hosts[host][1]) / 'continue', os.O_WRONLY | os.O_NONBLOCK)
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

    def test_manual_cleanup_check_is_read_only_and_host_scoped(self):
        second = self.seed(host=1, managed=False)
        unrelated = self.bridge(0).parent / 'other.ts'
        unrelated.write_text('unrelated extension')
        self.line(self.start(tag='v1.0.0', action='first-install', source=BASE, offered=BASE, required=BASE,
                             operation='status'), 'installed')
        self.line(self.start(), 'installed')
        self.line(self.start(action='inspect'), 'compatible')
        before = [(file.stat().st_ino, file.read_bytes()) for file in (self.bridge(0), self.slot())]
        self.line(self.start(host=1, action='review-cleanup'), 'external')
        self.line(self.start(action='review-cleanup'), 'manual-cleanup')
        self.line(self.start(action='remove'), 'unknown')  # Retired destructive wire action.
        self.assertEqual([(file.stat().st_ino, file.read_bytes()) for file in (self.bridge(0), self.slot())], before)
        self.assertEqual(unrelated.read_text(), 'unrelated extension')
        self.assertEqual(self.bridge(1).stat().st_ino, second)
        self.assertEqual((self.downloads(), self.downloads(host=1)), (2, 0))

    def test_cleanup_review_refuses_modified_bridge_or_slot(self):
        self.line(self.start(tag='v1.0.0', action='first-install', source=BASE, offered=BASE, required=BASE,
                             operation='status'), 'installed')
        self.line(self.start(), 'installed')
        original = self.bridge(0).read_bytes()
        self.slot().write_bytes(b'manual modification')
        self.line(self.start(action='review-cleanup'), 'conflict')
        self.assertEqual(self.bridge(0).read_bytes(), original)
        self.assertEqual(self.slot().read_bytes(), b'manual modification')
        self.bridge(0).write_bytes(b'manually replaced loader')
        self.line(self.start(action='review-cleanup'), 'external')
        self.assertEqual(self.bridge(0).read_bytes(), b'manually replaced loader')
        self.assertEqual(self.slot().read_bytes(), b'manual modification')
        self.assertEqual(self.downloads(), 2)

    def test_cleanup_boundary_preserves_a_manual_replacement(self):
        seed = self.install_seed()
        self.line(self.start(), 'installed')
        slot = self.slot().read_bytes()
        review = self.start(action='review-cleanup', at_cleanup_check=True)
        self.line(review, 'checking-cleanup')
        moved = self.bridge(0).with_suffix('.backup')
        self.bridge(0).rename(moved)
        self.seed(managed=False)
        self.resume_fetch()
        self.line(review, 'conflict')
        self.assertEqual(self.bridge(0).read_bytes(), payload(BASE))
        self.assertEqual(moved.read_bytes(), seed)
        self.assertEqual(self.slot().read_bytes(), slot)

    def test_swap_after_final_stat_can_only_return_a_read_only_observation(self):
        seed = self.install_seed()
        review = self.start(action='review-cleanup', after_cleanup_stat=True)
        self.line(review, 'after-cleanup-stat')
        original = self.bridge(0).with_suffix('.backup')
        self.bridge(0).rename(original)
        self.seed(managed=False)
        self.resume_fetch()
        self.line(review, 'manual-cleanup')
        self.assertEqual(self.bridge(0).read_bytes(), payload(BASE))
        self.assertEqual(original.read_bytes(), seed)
        self.line(self.start(action='review-cleanup'), 'external')

    def test_interruption_and_hash_mismatch_never_publish_staged_file(self):
        old = self.seed(host=1)
        proc = self.start(action='first-install', block=True)
        self.line(proc, 'fetching')
        proc.stdin.close()  # SSH sends EOF on the command channel.
        self.line(proc, 'failed')
        self.line(self.start(action='first-install', source=BASE), 'failed')
        self.assertFalse(self.bridge(0).exists())
        self.assertEqual(self.bridge(1).stat().st_ino, old)
        self.assertEqual(self.bridge(1).read_bytes(), payload(BASE))
        self.assertEqual(list(self.bridge(0).parent.glob('*.tmp')), [])

    def test_duplicate_attempts_download_and_publish_once(self):
        proc = self.start(action='first-install', block=True)
        self.line(proc, 'fetching')
        self.line(self.start(action='first-install'), 'conflict')
        self.resume_fetch()
        self.line(proc, 'installed')
        first = self.bridge(0).stat().st_ino
        self.line(self.start(), 'compatible')
        self.assertEqual(self.downloads(), 1)
        self.assertEqual(self.bridge(0).stat().st_ino, first)
        self.assertIn(LOADER_MARKER.decode(), os.listxattr(self.bridge(0)))
        self.assertFalse(self.slot().exists())

    def install_seed(self, host=0, schemas=BASE):
        self.line(self.start(host=host, action='first-install', tag='v1.0.0', offered=schemas, required=BASE,
                             source=schemas, operation='identity'), 'installed')
        return self.bridge(host).read_bytes()

    def test_managed_update_is_append_only_and_idempotent(self):
        seed = self.install_seed()
        first = self.bridge(0).stat().st_ino
        self.line(self.start(tag='v1.0.0', required=BASE, operation='identity'), 'compatible')
        self.line(self.start(required=BASE, operation='identity'), 'compatible')
        self.assertEqual(self.downloads(), 1)
        proc = self.start(block=True)
        self.line(proc, 'fetching')
        self.line(self.start(), 'conflict')
        self.resume_fetch()
        self.line(proc, 'installed')
        self.line(self.start(tag='v3.0.0'), 'compatible')
        extra = {**FULL, 'new-operation': 'example-v1'}
        self.line(self.start(tag='v1.0.0', required=extra, offered=extra, source=extra), 'conflict')
        self.assertEqual(self.downloads(), 2)
        self.assertEqual(self.bridge(0).stat().st_ino, first)
        self.assertEqual(self.bridge(0).read_bytes(), seed)
        self.assertEqual(self.slot().read_bytes(), payload(FULL))

    def test_managed_upgrade_can_change_the_selected_optional_schema(self):
        old = {**BASE, 'history-v1': 'branch-page-old', 'activity': 'pi-activity-v1'}
        seed = self.install_seed(schemas=old)
        offered = {**old, 'history-v1': FULL['history-v1']}
        self.line(self.start(offered=offered, action='inspect'), 'insufficient')
        self.assertEqual(self.downloads(), 1)
        self.line(self.start(offered=offered, source=offered), 'installed')
        self.line(self.start(offered=offered, source=offered), 'compatible')
        self.assertEqual(self.slot().read_bytes(), payload(offered))
        self.assertEqual(self.bridge(0).read_bytes(), seed)
        self.assertEqual(self.downloads(), 2)

    def test_managed_upgrade_cannot_drop_or_change_an_unrelated_schema(self):
        old = {**BASE, 'history-v1': 'branch-page-old', 'activity': 'pi-activity-v1'}
        seed = self.install_seed(schemas=old)
        for offered in (FULL, {**FULL, 'activity': 'pi-activity-other'}):
            with self.subTest(offered=offered):
                self.line(self.start(offered=offered, source=offered), 'insufficient')
        # Even listing another capability as required does not authorize a
        # second transition alongside the one selected by the live probe.
        offered = {**FULL, 'activity': 'pi-activity-other'}
        self.line(self.start(offered=offered, source=offered, required=offered), 'insufficient')
        self.assertEqual(self.downloads(), 1)
        self.assertFalse(self.slot().exists())
        self.assertEqual(self.bridge(0).read_bytes(), seed)

    def test_managed_upgrade_cannot_change_baseline_even_if_selected(self):
        seed = self.install_seed()
        offered = {**BASE, 'status': 'settlement-other'}
        self.line(self.start(offered=offered, source=offered, required=offered, operation='status'), 'insufficient')
        self.assertEqual(self.downloads(), 1)
        self.assertFalse(self.slot().exists())
        self.assertEqual(self.bridge(0).read_bytes(), seed)

    def test_interruption_and_wrong_hash_preserve_managed_seed(self):
        seed = self.install_seed()
        proc = self.start(block=True)
        self.line(proc, 'fetching')
        proc.stdin.close()
        self.line(proc, 'failed')
        self.line(self.start(source=BASE), 'failed')
        self.assertFalse(self.slot().exists())
        self.assertEqual(self.bridge(0).read_bytes(), seed)
        self.assertEqual(list(self.bridge(0).parent.glob('*.tmp')), [])

    def test_manual_slot_at_update_commit_wins_and_is_never_adopted(self):
        seed = self.install_seed()
        proc = self.start(at_commit=True)
        self.line(proc, 'committing')
        self.slot().write_bytes(b'manual')
        self.slot().chmod(0o600)
        self.resume_fetch()
        self.line(proc, 'conflict')
        self.line(self.start(), 'conflict')
        self.assertEqual(self.slot().read_bytes(), b'manual')
        self.assertEqual(self.bridge(0).read_bytes(), seed)
        self.assertEqual(self.downloads(), 2)

    def test_removed_loader_at_update_commit_does_not_overwrite_manual_entry(self):
        seed = self.install_seed()
        proc = self.start(at_commit=True)
        self.line(proc, 'committing')
        archived = self.bridge(0).with_suffix('.backup')
        self.bridge(0).rename(archived)
        self.seed(managed=False)
        self.resume_fetch()
        self.line(proc, 'unconfirmed')
        self.assertEqual(archived.read_bytes(), seed)
        self.assertEqual(self.bridge(0).read_bytes(), payload(BASE))
        self.line(self.start(), 'external')

    def node_with_type_stripping(self):
        node = shutil.which('node')
        if not node:
            self.skipTest('Node.js 22.18 or later required')
        supports_strip = subprocess.run([node, '-e', 'process.exit(typeof require("node:module").stripTypeScriptTypes === "function" ? 0 : 1)'],
                                        check=False).returncode == 0
        if not supports_strip:
            self.skipTest('Node.js type stripping not available')
        return node

    def test_release_asset_loader_registers_real_bridge_factory(self):
        node = self.node_with_type_stripping()
        self.install_seed()
        raw = Path(__file__).with_name('kelpi-bridge.ts').read_bytes()
        offered = json.loads(re.search(rb'^const capabilities = (\{.*?^\});$', raw, re.M | re.S)[1])
        self.line(self.start(raw=raw, offered=offered), 'installed')
        self.assertEqual(self.slot().read_bytes(), raw)
        # Run the actual published asset factory without starting a bridge socket or contacting a model.
        js = '''
import { pathToFileURL } from 'node:url';
const events = [];
const { default: load } = await import(pathToFileURL(process.argv[1]).href);
await load({on: name => events.push(name)});
console.log(JSON.stringify(events));
'''
        result = subprocess.run([node, '--input-type=module', '-e', js, str(self.bridge(0))],
                                env={'PATH': os.environ['PATH'], 'HOME': str(self.root)},
                                capture_output=True, text=True, check=True, timeout=15)
        self.assertEqual(json.loads(result.stdout).count('session_start'), 1)

    def start_pi(self, executable, marker, host=0):
        _, extensions, _, _ = self.hosts[host]
        agent = extensions.parent
        (agent / 'models.json').write_text(json.dumps({'providers': {'loopback': {
            'baseUrl': 'http://127.0.0.1:9/v1', 'api': 'openai-completions', 'apiKey': 'fixture',
            'models': [{'id': 'test'}],
        }}}))
        env = dict(PATH=os.environ['PATH'], HOME=str(self.root), PI_CODING_AGENT_DIR=str(agent),
                   KELPI_TEST_MARKER=str(marker), PI_SKIP_VERSION_CHECK='1', PI_TELEMETRY='0')
        proc = subprocess.Popen([executable, '--offline', '--mode', 'rpc', '--no-session',
                                 '--provider', 'loopback', '--model', 'test'], cwd=self.root, env=env,
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.addCleanup(self.cleanup_process, proc)
        proc.stdin.write(b'{"type":"get_state"}\n')
        proc.stdin.flush()
        self.assertTrue(select.select([proc.stdout], [], [], 10)[0], 'Pi RPC did not respond')
        response = json.loads(proc.stdout.readline())
        self.assertTrue(response['success'])
        return proc

    def test_pinned_pi_autodiscovers_only_loader_and_keeps_running_release(self):
        executable = os.environ.get('KELPI_TEST_PI')
        if not executable:
            self.skipTest('set KELPI_TEST_PI to the direct, unwrapped Pi 1.10.0 executable')
        seed = self.install_seed()
        other_seed = self.install_seed(host=1)
        first_marker = self.root / 'first-pi'
        first = self.start_pi(executable, first_marker)
        self.assertEqual([json.loads(line) for line in first_marker.read_text().splitlines()], [BASE])
        self.line(self.start(), 'installed')
        second_marker = self.root / 'new-pi'
        self.start_pi(executable, second_marker)
        self.assertEqual([json.loads(line) for line in second_marker.read_text().splitlines()], [FULL])
        self.assertEqual([json.loads(line) for line in first_marker.read_text().splitlines()], [BASE])
        self.assertIsNone(first.poll())
        self.assertEqual(self.bridge(0).read_bytes(), seed)
        # Even identical bytes and a copied xattr cannot activate on another installation.
        shutil.copy2(self.slot(), self.slot(host=1))
        os.setxattr(self.slot(host=1), 'user.kelpi.pi-slot-v1', os.getxattr(self.slot(), 'user.kelpi.pi-slot-v1'))
        self.line(self.start(host=1), 'conflict')
        foreign_marker = self.root / 'foreign-pi'
        self.start_pi(executable, foreign_marker, host=1)
        self.assertEqual([json.loads(line) for line in foreign_marker.read_text().splitlines()], [BASE])
        self.assertEqual(self.bridge(1).read_bytes(), other_seed)
        self.assertEqual(self.downloads(host=1), 1)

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
        proc = self.start(action='first-install', at_commit=True)
        self.line(proc, 'committing')
        manual = self.seed(managed=False)
        self.resume_fetch()
        self.line(proc, 'conflict')
        self.assertEqual(self.bridge(0).stat().st_ino, manual)
        self.assertEqual(self.bridge(0).read_bytes(), payload(BASE))
        self.assertNotIn(MARKER.decode(), os.listxattr(self.bridge(0)))
        self.assertEqual(self.bridge(1).stat().st_ino, other)
        self.assertEqual(list(self.bridge(0).parent.glob('*.tmp')), [])

    def test_first_install_refuses_a_manual_release_asset_before_download(self):
        manual = self.bridge(0).with_name('kelpi-bridge-v0.4.1.ts')
        original = Path(__file__).with_name('kelpi-bridge.ts').read_bytes()
        manual.write_bytes(original)
        inode = manual.stat().st_ino
        self.line(self.start(action='first-install'), 'conflict')
        self.assertEqual(self.downloads(), 0)
        self.assertFalse(self.bridge(0).exists())
        self.assertEqual(manual.stat().st_ino, inode)
        self.assertEqual(manual.read_bytes(), original)

    def test_first_install_rechecks_manual_release_during_preparation_and_at_commit(self):
        original = Path(__file__).with_name('kelpi-bridge.ts').read_bytes()
        for host, phase in enumerate(('fetching', 'committing')):
            with self.subTest(phase=phase):
                proc = self.start(host=host, action='first-install', block=phase == 'fetching',
                                  at_commit=phase == 'committing')
                self.line(proc, phase)
                manual = self.bridge(host).with_name('kelpi-bridge-v0.4.1.ts')
                manual.write_bytes(original)
                inode = manual.stat().st_ino
                self.resume_fetch(host)
                self.line(proc, 'conflict')
                self.assertEqual(self.downloads(host), 1)
                self.assertFalse(self.bridge(host).exists())
                self.assertEqual(manual.stat().st_ino, inode)
                self.assertEqual(manual.read_bytes(), original)

    def test_pinned_pi_uses_only_the_manual_release_if_one_is_added_later(self):
        executable = os.environ.get('KELPI_TEST_PI')
        if not executable:
            self.skipTest('set KELPI_TEST_PI to the direct, unwrapped Pi 1.10.0 executable')
        seed = self.install_seed()
        manual = self.bridge(0).with_name('kelpi-bridge-v0.4.1.ts')
        manual.write_bytes(payload(FULL))
        marker = self.root / 'manual-pi'
        self.start_pi(executable, marker)
        self.assertEqual([json.loads(line) for line in marker.read_text().splitlines()], [FULL])
        self.line(self.start(), 'external')
        self.assertEqual(self.downloads(), 1)
        self.assertEqual(self.bridge(0).read_bytes(), seed)
        self.assertEqual(manual.read_bytes(), payload(FULL))

        # Pi also auto-discovers links to a valid release outside this directory.
        target = self.root / 'manual-target.ts'
        manual.rename(target)
        manual.symlink_to(target)
        marker = self.root / 'linked-manual-pi'
        self.start_pi(executable, marker)
        self.assertEqual([json.loads(line) for line in marker.read_text().splitlines()], [FULL])
        self.assertEqual(manual.readlink(), target)
        self.assertEqual(target.read_bytes(), payload(FULL))

    def test_pinned_pi_uses_managed_bridge_beside_a_dangling_manual_release(self):
        executable = os.environ.get('KELPI_TEST_PI')
        if not executable:
            self.skipTest('set KELPI_TEST_PI to the direct, unwrapped Pi 1.10.0 executable')
        seed = self.install_seed()
        manual = self.bridge(0).with_name('kelpi-bridge-v0.4.1.ts')
        manual.symlink_to('absent-release.ts')
        inode = manual.lstat().st_ino
        marker = self.root / 'dangling-manual'
        self.start_pi(executable, marker)
        self.assertEqual([json.loads(line) for line in marker.read_text().splitlines()], [BASE])
        self.assertEqual(manual.lstat().st_ino, inode)
        self.assertEqual(os.readlink(manual), 'absent-release.ts')
        self.line(self.start(), 'external')  # Name-only refusal still protects the manual entry.
        self.assertEqual(self.downloads(), 1)
        self.assertEqual(self.bridge(0).read_bytes(), seed)

    def test_loader_uses_managed_bridge_beside_empty_or_truncated_release(self):
        node = self.node_with_type_stripping()
        seed = self.install_seed()
        manual = self.bridge(0).with_name('kelpi-bridge-v0.4.1.ts')
        for kind, data in (('empty', b''), ('truncated', b'export default function (pi) {')):
            with self.subTest(kind=kind):
                manual.write_bytes(data)
                inode = manual.stat().st_ino
                marker = self.root / f'manual-{kind}'
                # Pi itself refuses to start when an auto-discovered regular file
                # is malformed. Exercise the managed factory without that fatal discovery step.
                js = '''
import { pathToFileURL } from 'node:url';
const { default: load } = await import(pathToFileURL(process.argv[1]).href);
await load({});
'''
                subprocess.run([node, '--input-type=module', '-e', js, str(self.bridge(0))],
                               env={'PATH': os.environ['PATH'], 'HOME': str(self.root), 'KELPI_TEST_MARKER': str(marker)},
                               capture_output=True, check=True, timeout=15)
                self.assertEqual([json.loads(line) for line in marker.read_text().splitlines()], [BASE])
                self.assertEqual(manual.stat().st_ino, inode)
                self.assertEqual(manual.read_bytes(), data)
                self.line(self.start(), 'external')
                self.assertEqual(self.downloads(), 1)
                self.assertEqual(self.bridge(0).read_bytes(), seed)

    def test_explicit_first_install_rechecks_for_orphaned_slots(self):
        proc = self.start(action='first-install', block=True)
        self.line(proc, 'fetching')
        self.slot().write_bytes(b'orphaned')
        self.resume_fetch()
        self.line(proc, 'conflict')
        self.line(self.start(action='first-install'), 'conflict')
        self.assertEqual(self.downloads(), 1)
        self.assertEqual(self.slot().read_bytes(), b'orphaned')
        self.assertFalse(self.bridge(0).exists())

    def test_first_install_does_not_acknowledge_publication_in_detached_directory(self):
        proc = self.start(action='first-install', at_commit=True)
        self.line(proc, 'committing')
        approved, detached = self.replace_approved_directory()
        self.resume_fetch(directory=detached)
        self.line(proc, 'unconfirmed')
        self.assertEqual(list(approved.iterdir()), [self.bridge(0)])
        self.assertEqual(self.bridge(0).read_bytes(), b'manual replacement')
        self.assertTrue((detached / self.bridge(0).name).is_file())

    def test_update_does_not_acknowledge_publication_in_detached_directory(self):
        seed = self.install_seed()
        proc = self.start(at_commit=True)
        self.line(proc, 'committing')
        approved, detached = self.replace_approved_directory()
        self.resume_fetch(directory=detached)
        self.line(proc, 'unconfirmed')
        self.assertEqual(list(approved.iterdir()), [self.bridge(0)])
        self.assertEqual(self.bridge(0).read_bytes(), b'manual replacement')
        self.assertEqual((detached / self.bridge(0).name).read_bytes(), seed)
        self.assertEqual((detached / self.slot().name).read_bytes(), payload(FULL))

    def replace_approved_directory(self):
        approved = self.bridge(0).parent
        detached = approved.with_name('detached')
        approved.rename(detached)
        approved.mkdir(mode=0o700)
        self.bridge(0).write_bytes(b'manual replacement')
        return approved, detached

    def test_new_install_refusals_and_wrong_pin(self):
        self.line(self.start(action='inspect'), 'missing')
        self.line(self.start(), 'missing')
        self.assertEqual(self.downloads(), 0)
        self.line(self.start(action='first-install'), 'installed')
        self.line(self.start(action='first-install'), 'conflict')
        self.assertEqual(self.downloads(), 1)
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
        self.assertIn(LOADER_MARKER.decode(), os.listxattr(self.bridge(0)))
        self.assertTrue(self.bridge(1).is_symlink())


if __name__ == '__main__':
    unittest.main()
