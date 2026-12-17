from contextlib import contextmanager
from pathlib import Path
import socket
import subprocess
import time
from urllib.error import URLError
from urllib.request import urlopen


@contextmanager
def proxy(binary, pocketbase, directory, apks):
    directory.mkdir()
    (directory / 'logs').mkdir()
    (directory / 'temp').mkdir()
    deployment = (Path(__file__).resolve().parents[1] / 'deploy' / 'couple.example.com.conf').read_text(encoding='utf-8')
    limit, _, tls_server = deployment.split('\nserver {')
    with socket.socket() as listener:
        listener.bind(('127.0.0.1', 0))
        port = listener.getsockname()[1]
    local_server = tls_server.replace('listen 443 ssl;', f'listen 127.0.0.1:{port};')
    local_server = '\n'.join(line for line in local_server.splitlines() if not line.strip().startswith('ssl_'))
    local_server = local_server.replace('http://127.0.0.1:18091', pocketbase)
    local_server = local_server.replace('/srv/twogether-alpha/ota/apk/', f'"{apks.as_posix()}/"')
    (directory / 'nginx.conf').write_text(
        f'daemon off; master_process off; pid logs/nginx.pid; error_log stderr; events {{}} http {{ '
        f'client_body_temp_path temp/client_body; proxy_temp_path temp/proxy; access_log off; '
        f'fastcgi_temp_path temp/fastcgi; uwsgi_temp_path temp/uwsgi; scgi_temp_path temp/scgi; '
        f'{limit} server {{ {local_server} }}',
        encoding='utf-8',
    )
    with (directory / 'stderr.log').open('w+') as log:
        process = subprocess.Popen([binary, '-p', directory.as_posix() + '/', '-c', 'nginx.conf'],
                                   stderr=log, cwd=directory)
        try:
            origin = f'http://127.0.0.1:{port}'
            for _ in range(50):
                if process.poll() is not None:
                    break
                try:
                    with urlopen(origin + '/api/health', timeout=1):
                        break
                except URLError:
                    time.sleep(0.1)
            else:
                raise RuntimeError('Nginx did not start')
            if process.poll() is not None:
                log.seek(0)
                raise RuntimeError(log.read())
            yield origin
        finally:
            if process.poll() is None:
                process.terminate()
            process.wait(timeout=10)
