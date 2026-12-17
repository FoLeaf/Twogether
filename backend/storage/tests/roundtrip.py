"""Opt-in, real transfer with a synthetic payload. Needs Python 3 and cryptography."""
import base64
import getpass
import hashlib
import http.client
import json
import os
import secrets
import sys
from urllib.parse import urlsplit
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

BLOCK = 10 * 1024 * 1024
BASE = "/api/storage/v1/objects"


def request(url, method, payload, headers, status, limit):
    parsed = urlsplit(url)
    if parsed.scheme != 'https' or parsed.username or parsed.password:
        raise ValueError("HTTPS required")
    conn = http.client.HTTPSConnection(parsed.hostname, parsed.port or 443, timeout=60)
    try:
        path = parsed.path + ('?' + parsed.query if parsed.query else '')
        conn.request(method, path, payload, headers)
        response = conn.getresponse()
        if response.status != status:
            raise RuntimeError(f'{method} got HTTP {response.status}, expected {status}')
        data = response.read(limit + 1)
        if len(data) > limit:
            raise ValueError('Unexpected response size')
        return data
    finally:
        conn.close()


def run(api, amount):
    key = secrets.token_bytes(32)
    aes = AESGCM(key)
    plain = os.urandom(amount)
    chunks = []
    for offset in range(0, amount, BLOCK - 28):
        nonce = secrets.token_bytes(12)
        chunks.append(nonce + aes.encrypt(nonce, plain[offset:offset + BLOCK - 28], None))
    ciphertext = b''.join(chunks)
    manifest = dict(
        mediaType="video/mp4", bytes=len(ciphertext), shared=False,
        md5=hashlib.md5(ciphertext).hexdigest(),
        sha256=hashlib.sha256(ciphertext).hexdigest(),
        partMD5=[hashlib.md5(c).hexdigest() for c in chunks],
        key=base64.b64encode(key).decode('ascii'),
    )
    resource = '/' + api('POST', '', 201, manifest)['id']
    print('Synthetic object', resource)
    try:
        for number, chunk in enumerate(chunks, 1):
            grant = api('POST', resource + '/parts/' + str(number), 200)
            request(grant['url'], 'PUT', chunk, grant['headers'], 200, 65536)
        api('POST', resource + '/complete', 200)
        grant = api('POST', resource + '/download', 200)
        raw = request(grant['url'], 'GET', None, grant.get('headers') or {}, 200, len(ciphertext))
        if hashlib.sha256(raw).hexdigest() != manifest['sha256']:
            raise ValueError('Ciphertext mismatch')
        decryptor = AESGCM(base64.b64decode(grant['key']))
        restored = []
        for start in range(0, len(raw), BLOCK):
            chunk = raw[start:start + BLOCK]
            restored.append(decryptor.decrypt(chunk[:12], chunk[12:], None))
        if b''.join(restored) != plain:
            raise ValueError('Plaintext mismatch')
        print('Verified', len(raw), 'bytes, parts', len(chunks))
    finally:
        api('DELETE', resource, 204)
        print('Deleted test object')


if __name__ == '__main__':
    origin = sys.argv[1].rstrip('/')
    token = getpass.getpass('Test PocketBase member token: ')
    def member_api(method, path, expected, data=None):
        body = json.dumps(data).encode() if data else None
        payload = request(origin + BASE + path, method, body,
                          {'Authorization':token, 'Content-Type':'application/json'}, expected, 65536)
        return json.loads(payload or b'{}')
    run(member_api, BLOCK + 1024 * 1024)
