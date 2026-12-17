import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import time
from urllib.request import urlopen

BACKEND = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BACKEND))
import admin
from deploy.release_guard import require_test_host


def run(binary, directory):
    require_test_host()
    flags = [f'--dir={directory}', f'--hooksDir={BACKEND / "pb_hooks"}',
             f'--migrationsDir={BACKEND / "pb_migrations"}', '--automigrate=false']
    account = 'admin@example.test'
    password = secrets.token_hex(20)
    subprocess.run([binary, 'migrate', 'up', *flags], check=True)
    subprocess.run([binary, 'superuser', 'upsert', account, password, *flags], check=True)
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    url = f'http://127.0.0.1:{port}'
    with (Path(directory) / 'server.log').open('w+') as log:
        manifest = Path(directory) / 'ota' / 'state' / 'current.json'
        manifest.parent.mkdir(parents=True)
        manifest.write_text('{"highestVersionCode":13,"release":null}', encoding='utf-8')
        server = subprocess.Popen([binary, 'serve', f'--http=127.0.0.1:{port}', *flags], stdout=log, stderr=log,
                                  env=os.environ | {'TWOGETHER_OTA_MANIFEST': str(manifest), 'COUPLE_INVITE_CODE': 'test-invite'})
        try:
            for _ in range(50):
                try:
                    with urlopen(url + '/api/health', timeout=1):
                        break
                except OSError:
                    time.sleep(0.2)
            token = admin.authenticate(url, account, password)
            users = [dict(email=f'{key.lower()}@example.test', name=key, password=secrets.token_hex(12)) for key in 'AB']
            admin.provision(url, token, *users)
            outsider = dict(email='outsider@example.test', password=secrets.token_hex(12), displayName='Outsider')
            admin.request(url, 'collections/members/records', outsider | {'passwordConfirm': outsider['password']}, token)
            outsider_token = admin.request(url, 'collections/members/auth-with-password',
                                           {'identity': outsider['email'], 'password': outsider['password']})['token']
            env = os.environ | {'COUPLE_TEST_URL': url, 'COUPLE_TEST_OUTSIDER_TOKEN': outsider_token,
                                'COUPLE_TEST_ADMIN_TOKEN': token, 'COUPLE_TEST_OTA_MANIFEST': str(manifest)}
            for key, user in zip('AB', users):
                for field in ('email', 'password'):
                    env[f'COUPLE_TEST_{key}_{field.upper()}'] = user[field]
            subprocess.run([sys.executable, str(BACKEND / 'tests' / 'api_test.py'), *sys.argv[2:]], env=env, check=True)
        except Exception:
            log.seek(0)
            print(log.read(), file=sys.stderr)
            raise
        finally:
            server.terminate()
            server.wait(timeout=10)


if __name__ == '__main__':
    if len(sys.argv) < 2:
        raise SystemExit('Usage: python backend/tests/run.py /path/to/pocketbase [unittest test name]')
    with tempfile.TemporaryDirectory() as directory:
        run(str(Path(sys.argv[1]).resolve()), directory)
