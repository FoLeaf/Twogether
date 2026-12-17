"""Exercise real map teardown on a signed-in ARM64 phone in portrait orientation.

Enable the home map first. Opening chat may mark messages read. No content is
saved or printed. Example: python app/tests/map_tab_smoke.py SERIAL --rounds 3
"""
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = 'app.couplespace.twogether'


def adb(serial, *args):
    result = subprocess.run(['adb', '-s', serial, *args], capture_output=True, timeout=20)
    if result.returncode:
        raise RuntimeError('ADB command failed: ' + args[0])
    return result.stdout.decode('utf-8', 'replace').strip()


def window(serial):
    xml = adb(serial, 'exec-out', 'uiautomator', 'dump', '/dev/tty')
    if '<hierarchy' not in xml or '</hierarchy>' not in xml:
        raise RuntimeError('No accessibility tree')
    root = ET.fromstring(xml[xml.index('<hierarchy'):xml.index('</hierarchy>') + 12])
    return [node for node in root.iter('node') if node.get('package') == PACKAGE]


def assert_alive(serial, pid, target):
    result = subprocess.run(['adb', '-s', serial, 'shell', 'pidof', PACKAGE], capture_output=True, timeout=5)
    if result.stdout.decode().strip() == pid:
        return
    time.sleep(1)
    crash = adb(serial, 'logcat', '-b', 'crash', '-d', '-v', 'brief')
    stack = crash.split('pid: ' + pid + ',')[-1].split('pid: ')[0] if 'pid: ' + pid + ',' in crash else ''
    if 'GLMapEngine.destroyAMapEngine' in stack and 'Pointer tag for' in stack:
        raise SystemExit(f'FAIL {target}: AMap pointer tag truncated during map teardown')
    raise SystemExit(f'FAIL {target}: application process exited or restarted')


def switch(serial, pid, nodes, target):
    options = []
    for node in nodes:
        if node.get('text') in ('我们', '聊天', '记录'):
            left, top, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
            options.append((top, node.get('text'), (left + right) // 2, (top + bottom) // 2))
    if not options:
        raise RuntimeError('Bottom navigation not visible')
    row = [item for item in options if item[0] == max(options)[0]]
    if sorted(item[1] for item in row) != sorted(['我们', '聊天', '记录']):
        raise RuntimeError('Cannot identify the three bottom tabs')
    _, _, x, y = next(item for item in row if item[1] == target)
    focus = adb(serial, 'shell', 'dumpsys', 'window')
    if not any('mCurrentFocus=' in line and PACKAGE + '/' in line for line in focus.splitlines()):
        raise RuntimeError('Unlock the phone and return to the app')
    adb(serial, 'shell', 'input', 'tap', str(x), str(y))
    time.sleep(2)
    assert_alive(serial, pid, target)
    nodes = window(serial)
    assert_alive(serial, pid, target)
    if target == '聊天':
        if not any('EditText' in n.get('class', '') for n in nodes):
            raise SystemExit('FAIL: chat input missing')
    elif target == '我们':
        if not any(n.get('text') == '双人地图' for n in nodes):
            raise SystemExit('FAIL: home map missing')
        if any(n.get('text') in ('开启高德地图', '底图加载失败，重试', '地图服务未配置') for n in nodes):
            raise SystemExit('Map unavailable. Enable the home map before testing.')
    elif sum(n.get('text') == '记录' for n in nodes) < 2:
        raise SystemExit('FAIL: records header missing')
    print('PASS', target, 'pid', pid, flush=True)
    return nodes


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('serial')
    parser.add_argument('--rounds', type=int, default=2)
    args = parser.parse_args()
    serial = args.serial
    adb(serial, 'shell', 'am', 'start', '-W', '-n', PACKAGE + '/.MainActivity')
    time.sleep(2)
    pid = adb(serial, 'shell', 'pidof', PACKAGE)
    nodes = switch(serial, pid, window(serial), '我们')
    for _ in range(args.rounds):
        for tab in ('聊天', '我们', '记录', '我们'):
            nodes = switch(serial, pid, nodes, tab)
