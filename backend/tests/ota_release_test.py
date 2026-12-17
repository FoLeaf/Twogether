from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


COMMAND = Path(__file__).resolve().parents[1] / 'deploy' / 'ota_release.py'
SIGNER = 'a' * 64


@unittest.skipUnless(os.name == 'posix', 'requires Linux publish host')
class OtaReleaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.command('init', '13', SIGNER)

    def command(self, action, *args, data=None, success=True):
        result = subprocess.run([sys.executable, str(COMMAND), action, str(self.root), *args],
                                input=data, capture_output=True, timeout=15)
        self.assertEqual(success, result.returncode == 0, result.stderr.decode())

    def upload(self, code, payload, delivered=None, signer=SIGNER, success=True):
        sha = hashlib.sha256(payload).hexdigest()
        metadata = dict(packageName='app.couplespace.twogether', versionCode=code,
                        versionName=f'Test-{code}', sizeBytes=len(payload), sha256=sha, signerSha256=signer, notes='Test')
        self.command('receive', data=json.dumps(metadata).encode() + b'\n' +
                     (payload if delivered is None else delivered), success=success)
        return sha

    def release(self):
        return json.loads((self.root / 'state/current.json').read_text(encoding='utf-8'))['release']

    def test_failed_upload_leaves_previous_release_and_withdraw_keeps_highest_version(self):
        self.assertIsNone(self.release())
        self.upload(13, b'old', success=False)
        sha = self.upload(14, b'current')
        self.upload(15, b'next', delivered=b'nex', success=False)
        self.upload(15, b'next', delivered=b'fail', success=False)
        self.upload(15, b'next', signer='b' * 64, success=False)
        self.assertEqual(sha, self.release()['sha256'])
        self.assertEqual(b'current', (self.root / f'apk/14/{sha}.apk').read_bytes())
        self.command('withdraw', '13', success=False)
        self.command('withdraw', '14')
        self.assertIsNone(self.release())
        self.upload(14, b'current', success=False)
        self.upload(15, b'next')
        self.assertEqual(15, self.release()['versionCode'])

    def test_concurrent_publications_cannot_reuse_a_version(self):
        def upload(payload):
            try:
                return self.upload(14, payload)
            except AssertionError:
                return None

        with ThreadPoolExecutor(max_workers=2) as publishers:
            results = list(publishers.map(upload, (b'apk-one', b'apk-two')))
        published = [sha for sha in results if sha is not None]
        self.assertEqual(1, len(published))
        self.assertEqual(published[0], self.release()['sha256'])
        self.assertEqual([f'{published[0]}.apk'], [apk.name for apk in (self.root / 'apk/14').iterdir()])


if __name__ == '__main__':
    unittest.main()
