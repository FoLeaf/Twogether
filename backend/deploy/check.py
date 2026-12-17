import argparse
import http.client
import json
import ssl
from urllib.parse import urlsplit


def check(origin, cafile=None, ota=False):
    url = urlsplit(origin)
    if url.scheme != 'https' or not url.hostname or url.path not in ('', '/') or any(
        (url.username, url.password, url.query, url.fragment)
    ):
        raise ValueError('请输入 HTTPS 服务地址。')
    context = ssl.create_default_context(cafile=cafile)

    def request(path, method='GET'):
        connection = http.client.HTTPSConnection(url.hostname, url.port, context=context, timeout=8)
        try:
            connection.request(method, path, body=b'{}' if method == 'POST' else None,
                               headers={'Content-Type': 'application/json'} if method == 'POST' else {})
            return connection, connection.getresponse()
        except Exception:
            connection.close()
            raise

    def expect(path, statuses, method='GET'):
        connection, response = request(path, method)
        try:
            if response.status not in statuses:
                raise RuntimeError(f'{method} {path} 返回 {response.status}，预期 {statuses}。')
            return response.read(65536)
        finally:
            connection.close()

    expect('/api/health', (200,))
    for path, method in [
        ('/_/', 'GET'),
        ('/api/collections/_superusers/auth-with-password', 'POST'),
        ('/api/couple/provision', 'POST'),
    ]:
        expect(path, (404,), method)

    spaces = json.loads(expect('/api/collections/spaces/records', (200,)))
    if spaces['items']:
        raise RuntimeError('未登录请求返回了共享空间。')
    expect('/api/couple/register', (400,), 'POST')
    expect('/api/couple/profile', (401,), 'PUT')
    expect('/api/couple/pairing', (401,))
    expect('/api/couple/pairing', (401,), 'POST')
    expect('/api/collections/pair_requests/records', (404,))
    expect('/api/couple/period', (401,))
    expect('/api/couple/period/activity', (401,))
    expect('/api/collections/period_feedback/records', (400,), 'POST')
    expect('/api/couple/period-preferences', (401,), 'PUT')
    expect('/api/couple/reaction/000000000000000', (401,), 'PUT')
    if ota:
        expect('/api/couple/updates/latest', (401,))
        expect('/api/couple/updates/apk/1', (401,))
        expect('/internal/twogether-ota/1/' + '0' * 64 + '.apk', (404,))

    connection, response = request('/api/realtime')
    try:
        if response.status != 200 or response.headers.get_content_type() != 'text/event-stream':
            raise RuntimeError('实时连接未返回 SSE。')
        for _ in range(8):
            line = response.readline(4096)
            if line.startswith(b'event:') and line[6:].strip() == b'PB_CONNECT':
                break
            if not line:
                raise RuntimeError('实时连接在收到 PB_CONNECT 之前结束。')
        else:
            raise RuntimeError('实时连接未收到 PB_CONNECT。')
    finally:
        connection.close()


def main():
    parser = argparse.ArgumentParser(description='检查「靠近点」的 HTTPS 入口。')
    parser.add_argument('origin', help='App 使用的 HTTPS 服务地址')
    parser.add_argument('--ca-file', help='联调环境的可信 CA 证书文件')
    parser.add_argument('--ota', action='store_true', help='同时检查 Alpha OTA 入口')
    args = parser.parse_args()
    try:
        check(args.origin, args.ca_file, args.ota)
    except (KeyError, ValueError, OSError, http.client.HTTPException, RuntimeError) as error:
        parser.exit(1, f'检查失败 · {error}\n')
    print('HTTPS、健康检查、管理入口隔离、匿名访问规则和实时连接通过。')


if __name__ == '__main__':
    main()
