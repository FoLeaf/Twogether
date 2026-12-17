import argparse
import getpass
import json
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, urlopen


def request(url, route, body, token=None, method='POST'):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token
    payload = json.dumps(body).encode() if body is not None else None
    with urlopen(Request(url + '/api/' + route, payload, headers, method=method), timeout=20) as response:
        return None if response.status == 204 else json.load(response)


def authenticate(url, email, password):
    return request(url, 'collections/_superusers/auth-with-password', {'identity': email, 'password': password})['token']


def provision(url, token, first, second):
    request(url, 'couple/provision', {'first': first, 'second': second}, token)


def reset(url, token, identity, password):
    if not 12 <= len(password) <= 72:
        raise SystemExit('临时密码需为 12 至 72 个字符。')
    field = 'email' if '@' in identity else 'username'
    query = urlencode({'perPage': 2, 'filter': f'{field} = ' + json.dumps(identity.strip().lower())})
    members = request(url, 'collections/members/records?' + query, None, token, 'GET')['items']
    if len(members) != 1:
        raise SystemExit('未找到该成员。')
    request(url, 'collections/members/records/' + members[0]['id'],
            {'password': password, 'passwordConfirm': password, 'mustChange': True}, token, 'PATCH')


def member(index):
    identity = input(f'成员 {index} 用户名或邮箱：').strip()
    field = 'email' if '@' in identity else 'username'
    return {field: identity, 'name': input(f'成员 {index} 称呼：').strip(),
            'password': getpass.getpass(f'成员 {index} 临时密码：')}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('action', choices=['provision', 'reset'])
    parser.add_argument('--url', default='http://127.0.0.1:8090')
    parser.add_argument('--admin', required=True)
    args = parser.parse_args()
    url = args.url.rstrip('/')
    origin = urlsplit(url)
    if origin.scheme != 'https' and origin.hostname not in ('127.0.0.1', 'localhost', '::1'):
        parser.error('远程管理连接需要 HTTPS。')
    token = authenticate(url, args.admin, getpass.getpass('管理员密码：'))
    if args.action == 'provision':
        provision(url, token, member(1), member(2))
        print('共享空间及两个账号已建立。')
    else:
        reset(url, token, input('成员用户名或邮箱：').strip(), getpass.getpass('新临时密码：'))
        print('密码已重置。该成员需要重新登录并改密。')


if __name__ == '__main__':
    main()
