"""Run with the isolated PocketBase executable, never a live media bridge."""
import json
import os
import runpy
import secrets
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class ObjectSizes(BaseHTTPRequestHandler):
    def do_POST(self):
        assert self.path == '/internal/media/validate'
        assert self.headers['X-Media-Bridge'] == os.environ['MEDIA_BRIDGE_KEY']
        data = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        sizes = {k: 1000 for k in data['objects']}
        if 'e' * 32 in sizes:
            sizes['e' * 32] = 128 << 20
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.end_headers()
        self.wfile.write(json.dumps(dict(valid=True, sizes=sizes)).encode())


if __name__ == '__main__':
    with ThreadingHTTPServer(('127.0.0.1', 0), ObjectSizes) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        os.environ.update(MEDIA_BRIDGE_KEY=secrets.token_hex(24),
                          MEDIA_BRIDGE_ORIGIN=f'http://127.0.0.1:{server.server_port}',
                          ALBUM_MOCK_BRIDGE='1')
        sys.argv[2:] = ['PrivateSpaceTest.test_motion_photo']
        runpy.run_path(str(Path(__file__).with_name('run.py')), run_name='__main__')
