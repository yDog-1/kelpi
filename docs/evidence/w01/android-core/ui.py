from pathlib import Path
import os
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

adb = [os.environ['ADB'], '-H', '127.0.0.1', '-P', '20738', '-s', 'emulator-5690']

def run(*args):
    return subprocess.check_output([*adb, *args], timeout=25, text=True).strip()

def shell(command):
    return run('shell', command)

def nodes():
    shell('uiautomator dump /data/local/tmp/w01.xml')
    xml = run('exec-out', 'cat', '/data/local/tmp/w01.xml')
    return [n.attrib for n in ET.fromstring(xml).iter('node')]

def lookup(key, value, tries=6):
    for _ in range(tries):
        ns = nodes()
        for n in ns:
            if n.get(key) == value and n['bounds'] != '[0,0][0,0]':
                return n
        time.sleep(.35)
    raise RuntimeError(f'No visible node {key}={value}' if not value.startswith('Host fingerprint:') else 'Host fingerprint did not match serial pin')

def tap(n):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', n['bounds']))
    shell(f'input tap {(x1+x2)//2} {(y1+y2)//2}')
    time.sleep(.3)

def fill(label, text, delete=False):
    tap(lookup('text', label))
    # Long RSA pins can be truncated by a single Android input text call.
    commands = ['input keycombination 113 29'] if delete else []
    commands.extend(f"input text {shlex.quote(text[offset:offset + 32].replace(' ', '%s'))}"
                    for offset in range(0, len(text), 32))
    shell('; '.join(commands))
    shell('input keyevent KEYCODE_BACK')
    time.sleep(.4)

if __name__ == '__main__':
    import sys
    if sys.argv[1] == 'start':
        shell('wm density 280')
        time.sleep(1)
        fill('Host', '127.0.0.1')
        fill('Port', '22222', delete=True)
        lookup('text', '22222')
        fill('Username', 'w01')
        advanced = next((n for n in nodes() if n.get('text') == 'Advanced: paste a host key'
                         and n.get('bounds') != '[0,0][0,0]' and n.get('enabled') == 'true'), None)
        if advanced:
            tap(advanced)
        pin = Path('server.pub').read_text().strip()
        fill('SSH host public key', pin)
        shell('input swipe 450 1540 450 930 450')
        expected = subprocess.check_output(['ssh-keygen', '-lf', 'server.pub'], text=True).split()[1]
        lookup('text', 'Host fingerprint: ' + expected)
        tap(lookup('class', 'android.widget.CheckBox'))
        tap(lookup('text', 'Generate key'))
        for _ in range(5):
            ns = nodes()
            for n in ns:
                if (re.fullmatch(r'ssh-rsa [A-Za-z0-9+/=]+(?: [a-zA-Z0-9@_.-]+)?', n['text'])
                        and n['text'].split()[1] != pin.split()[1]):
                    Path('kelpi.pub').write_text(n['text'] + '\n')
                    print('Verified the serial-derived host fingerprint in Kelpi; generated client public key in Kelpi')
                    sys.exit(0)
            shell('input swipe 450 1580 450 650 450')
        raise RuntimeError('Generated public key was not visible')
    elif sys.argv[1] == 'connect':
        for _ in range(3):
            ns = nodes()
            buttons = [n for n in ns if n['text'] == 'Save & Connect' and n['enabled'] == 'true']
            if buttons:
                tap(buttons[0])
                break
            shell('input swipe 450 1580 450 650 450')
        else:
            raise RuntimeError('Save & Connect not enabled/visible')
        address = sys.argv[2]
        lookup('text', address, tries=12)
        ns = nodes()
        visible = {n['text'] for n in ns if n['package'] == 'jp.ydog.kelpi'}
        assert {'Connected', 'Select a session'} <= visible
        entries = [n['text'] for n in ns if re.fullmatch(r't\d+[a-z]*(?: \(selected\))?', n['text']) and n['package'] == 'jp.ydog.kelpi']
        assert entries == [address], entries
        print(f'Android Select a session lists exactly {address}')
    elif sys.argv[1] == 'disconnect':
        tap(lookup('text', 'Disconnect'))
        lookup('text', 'Disconnected')
