from pathlib import Path
import json
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from deploy import release_guard as guard


class ReleaseGuardTest(unittest.TestCase):
    def test_no_test_server_on_live_host(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(guard, 'LIVE', Path(folder)):
            with self.assertRaises(SystemExit):
                guard.require_test_host()

    def test_reject_incident_memory_and_stalls(self):
        with self.assertRaises(ValueError):
            guard.check_memory(146748 * 1024, 0)
        with self.assertRaises(ValueError):
            guard.check_memory(500 * guard.MIB, 2)
        guard.check_memory(320 * guard.MIB, 0.12)

    def test_parse_headroom_not_free_or_swap(self):
        with tempfile.TemporaryDirectory() as folder:
            proc = Path(folder)
            (proc / 'pressure').mkdir()
            (proc / 'meminfo').write_text('MemFree: 40000 kB\nMemAvailable: 146748 kB\nSwapFree: 2097148 kB')
            (proc / 'pressure/memory').write_text('some avg10=4.50\nfull avg10=0.30 avg60=0.15')
            self.assertEqual((146748 * 1024, 0.3), guard.read_memory(proc))

    def test_backup_size(self):
        with self.assertRaises(ValueError):
            guard.check_space(700 * guard.MIB, 100 * guard.MIB)
        guard.check_space(720 * guard.MIB, 100 * guard.MIB)

    def test_reject_stale_receipt(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            binary = root / 'pocketbase'
            receipt = root / 'receipt'
            binary.write_bytes(b'linux')
            receipt.write_text(json.dumps(guard.fingerprint(guard.BACKEND, binary)))
            guard.verify(guard.BACKEND, binary, receipt)
            binary.write_bytes(b'changed')
            with self.assertRaises(ValueError):
                guard.verify(guard.BACKEND, binary, receipt)
