from pathlib import Path
import sys
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1] / 'deploy'))
from watch import changes


class WatchTest(unittest.TestCase):
    def setUp(self):
        self.report = dict(since=1, now=60, stale=False, incidents=[], last30d=[])

    def test_open_duplicate_resolve(self):
        self.report['incidents'] = [dict(id=1, opened=50, closed=0)]
        events, state = changes(self.report, {})
        self.assertEqual(len(events), 1)
        self.assertEqual(changes(self.report, state)[0], [])
        self.report['incidents'][0]['closed'] = 61
        events, state = changes(self.report, state)
        self.assertEqual(events[0]['closed'], 61)
        self.assertFalse(changes(self.report, state)[0])

    def test_manual_drill_is_not_automatic(self):
        self.report['last30d'] = [dict(account=2, kind='renew_check', passed=1)]
        self.assertEqual(changes(self.report, {})[0], [])
        self.report['last30d'].append(dict(account=2, kind='renew', passed=1))
        events, state = changes(self.report, {})
        self.assertEqual(events, ['automatic_renewal_account_2'])
        self.assertFalse(changes(self.report, state)[0])

    def test_milestones_and_gap(self):
        _, state = changes(self.report,{})
        self.report['now'] += 86400
        events,state=changes(self.report,state)
        self.assertIn('hourly_check_gap', events)
        self.assertIn(dict(observationDays=1),events)
        self.assertEqual(changes(self.report,state)[0],[])
        self.report['stale']=True
        events,state=changes(self.report,state)
        self.assertEqual(events,['probe_stale'])
        self.report['stale']=False
        self.assertEqual(changes(self.report,state)[0],['probe_fresh'])


if __name__=='__main__':
    unittest.main()
