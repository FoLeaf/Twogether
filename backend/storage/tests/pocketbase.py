"""Run the member-auth contract against a disposable instance on the build machine."""
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import time
from urllib.request import urlopen

BASE = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(BASE))
import admin
from deploy.release_guard import require_test_host


def verify(binary, path):
    flags = [f'--dir={path}', f'--hooksDir={BASE / "pb_hooks"}',
             f'--migrationsDir={BASE / "pb_migrations"}', '--automigrate=false']
    account, secret = 'operator@example.test', secrets.token_hex(20)
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        host = f'127.0.0.1:{sock.getsockname()[1]}'
    url = 'http://' + host
    subprocess.run([binary, 'migrate', 'up', *flags], check=True, stdout=subprocess.DEVNULL)
    subprocess.run([binary, 'superuser', 'upsert', account, secret, *flags],
                   check=True, stdout=subprocess.DEVNULL)
    server = subprocess.Popen([binary, 'serve', f'--http={host}', *flags], stdout=subprocess.DEVNULL)
    try:
        for _ in range(50):
            try:
                with urlopen(url + '/api/health', timeout=1):
                    break
            except OSError:
                time.sleep(.2)
        root = admin.authenticate(url, account, secret)
        pair = [dict(email=k+'@example.test', name=k, password=secrets.token_hex(16))
                for k in ('alice', 'bob')]
        admin.provision(url, root, *pair)
        def login(who):
            return admin.request(url, 'collections/members/auth-with-password',
                                 dict(identity=who['email'], password=who['password']))['token']
        ready = admin.request(url, 'couple/password', dict(oldPassword=pair[0]['password'],
                              password=secrets.token_hex(16)), login(pair[0]))['token']
        outsider = dict(email='outsider@example.test', displayName='Out', password=secrets.token_hex(16))
        admin.request(url, 'collections/members/records',
                      outsider | {'passwordConfirm': outsider['password']}, root)
        env = dict(os.environ, COUPLE_TEST_URL=url, COUPLE_TEST_READY_TOKEN=ready,
                   COUPLE_TEST_BLOCKED_TOKEN=login(pair[1]), COUPLE_TEST_OUTSIDER_TOKEN=login(outsider))
        subprocess.run(['go','test','-count=1','-run','^TestLivePocketBase$','-v','.'],
                       cwd=BASE / 'storage',env=env,check=True)
    finally:
        server.terminate()
        server.wait(timeout=12)


if __name__ == '__main__':
    require_test_host()
    with tempfile.TemporaryDirectory() as directory:
        verify(str(Path(sys.argv[1]).resolve(strict=True)), directory)
