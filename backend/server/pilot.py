"""Linux/WSL only. Compare letter handlers and rehearse restarts on disposable data."""
from contextlib import contextmanager
from http.client import HTTPConnection
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
from statistics import median
import subprocess
import sys
import tempfile
import time
from urllib.error import HTTPError

BACKEND = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BACKEND))
from admin import request
from deploy.release_guard import require_test_host


@contextmanager
def serve(binary, directory, mode):
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    addr = f'127.0.0.1:{port}'
    flags = [f'--dir={directory}/pb_data', f'--hooksDir={directory}/pb_hooks',
             f'--migrationsDir={directory}/pb_migrations', '--automigrate=false',
             '--hooksWatch=false', '--hooksPool=2', '--dev=false']
    env = os.environ | dict(TWOGETHER_LETTERS=mode, COUPLE_INVITE_CODE='pilot',
                            GOMEMLIMIT='220MiB', TWOGETHER_OTA_MANIFEST='')
    with tempfile.TemporaryFile() as log:
        server = subprocess.Popen([binary, 'serve', f'--http={addr}', *flags],
                                  stdout=log, stderr=log, env=env)
        try:
            url = 'http://' + addr
            for _ in range(100):
                if server.poll() is not None:
                    raise RuntimeError(f'{mode} server exited with code {server.returncode}')
                try:
                    request(url, 'health', None, method='GET')
                    break
                except OSError:
                    time.sleep(.1)
            else:
                raise TimeoutError(mode)
            yield url, server.pid
        finally:
            server.terminate()
            server.wait(timeout=10)


def pair(url):
    users = []
    for gender in ('female', 'male'):
        password = secrets.token_hex(16)
        users.append(request(url, 'couple/register', dict(
            username='u' + secrets.token_hex(6), gender=gender, inviteCode='pilot',
            password=password, passwordConfirm=password)))
    a, b = users
    invite = request(url, 'couple/pairing', dict(action='invite', uid=b['record']['id']), a['token'])
    request(url, 'couple/pairing', dict(action='accept', requestId=invite['outgoing']['id']), b['token'])
    return a['token'], b['token']


def measure(url, pid, token, expected):
    samples = []
    conn = HTTPConnection(url.split('//')[1], timeout=5)
    try:
        for i in range(550):
            start = time.perf_counter_ns()
            conn.request('GET', '/api/couple/letters', headers={'Authorization': token})
            response = conn.getresponse()
            data = response.read()
            elapsed = (time.perf_counter_ns() - start) / 1e6
            if response.status != 200 or json.loads(data) != expected:
                raise RuntimeError('Letter list changed across restarts')
            if i >= 50:
                samples.append(elapsed)
    finally:
        conn.close()
    status = Path(f'/proc/{pid}/status').read_text().splitlines()
    peak = next(int(line.split()[1]) for line in status if line.startswith('VmHWM:'))
    return median(samples), sorted(samples)[474], peak / 1024


def check_delivery(url, a, b, key):
    # Wait for a real cron tick. The sender created this item in the other implementation.
    end = time.monotonic() + 75
    while time.monotonic() < end:
        try:
            row = request(url, 'collections/messages/records/' + key, None, b, 'GET')
        except HTTPError as exc:
            if exc.code != 404:
                raise
            time.sleep(1)
            continue
        if row['kind'] != 'share' or row['body'] != '交接' or row['desktopTarget'] != 'letter':
            raise RuntimeError('Delivered message differs')
        if any(r['id'] == key for r in request(url, 'couple/letters', None, a, 'GET')['items']):
            raise RuntimeError('Delivered letter is still pending')
        return
    raise TimeoutError('Letter not delivered')


def pilot(binary, directory, delivery):
    # Avoid measuring WSL's Windows mount on each JavaScript module lookup.
    for folder in ('pb_hooks', 'pb_migrations'):
        target = Path(directory) / folder
        target.mkdir()
        for script in (BACKEND / folder).glob('*.js'):
            shutil.copyfile(script, target / script.name)
    route = 'couple/letters'
    with serve(binary, directory, 'js') as (url, _):
        a, b = pair(url)
        due = int(time.time() * 1000) + 3600000
        for i in range(24):
            request(url, f'{route}/{i:015d}', dict(body=f'样本 {i}', desktopTarget='letter', due=due+i), a, 'PUT')
        expected = request(url, route, None, a, 'GET')
        if len(expected['items']) != 24 or request(url, route, None, b, 'GET')['items']:
            raise RuntimeError('Invalid private queue')
    results = {'js': [], 'go': []}
    for mode in ('js', 'go', 'go', 'js', 'js', 'go', 'go', 'js'):
        with serve(binary, directory, mode) as (url, pid):
            trial = measure(url, pid, a, expected)
            results[mode].append(trial)
            print(mode, 'p50 %.3f ms, p95 %.3f ms, peak RSS %.2f MiB' % trial, flush=True)
    for mode, rows in results.items():
        print(mode, 'medians %.3f ms, %.3f ms, %.2f MiB' % tuple(map(median, zip(*rows))), flush=True)
    if delivery:
        for source, target in [('js', 'go'), ('go', 'js')]:
            key = secrets.token_hex(8)[:15]
            with serve(binary, directory, source) as (url, _):
                data = dict(body='交接', desktopTarget='letter', due=int(time.time()*1000) + 5000)
                request(url, route + '/' + key, data, a, 'PUT')
            with serve(binary, directory, target) as (url, _):
                if not any(r['id'] == key for r in request(url, route, None, a, 'GET')['items']):
                    raise RuntimeError('Pending letter missing on restart')
                check_delivery(url, a, b, key)
                print(f'{source} -> {target} delivery OK', flush=True)


if __name__ == '__main__':
    require_test_host()
    if not sys.platform.startswith('linux') or len(sys.argv) not in (2, 3) or sys.argv[2:] not in ([], ['--delivery']):
        raise SystemExit('Linux/WSL: python3 pilot.py /path/to/twogether [--delivery]')
    with tempfile.TemporaryDirectory() as directory:
        pilot(str(Path(sys.argv[1]).resolve(strict=True)), directory, '--delivery' in sys.argv)
