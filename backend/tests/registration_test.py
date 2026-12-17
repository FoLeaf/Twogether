"""Run against the isolated server provisioned by tests/run.py."""
from concurrent.futures import ThreadPoolExecutor
import os
import secrets
import unittest
from urllib.error import HTTPError

from api_test import call, login


class RegistrationTest(unittest.TestCase):
    def signup(self, name=None, **changes):
        fields = dict(username=name or 'u' + secrets.token_hex(6), password='Garden-123',
                      gender='female', passwordConfirm='Garden-123', inviteCode='test-invite')
        return call('couple/register', 'POST', fields | changes)

    def rejected(self, status, fn):
        with self.assertRaises(HTTPError) as result:
            fn()
        with result.exception as exc:
            self.assertEqual(status, exc.code)

    def action(self, user, action=None, **fields):
        return call('couple/pairing', 'POST' if action else 'GET',
                    dict(action=action, **fields) if action else None, user['token'])

    def member(self, gender='female'):
        return self.signup(gender=gender)

    def test_chinese_username(self):
        u = self.signup(' 小鹿 ')
        self.assertEqual(u['record']['id'], login('小鹿', 'Garden-123')['record']['id'])
        self.rejected(409, lambda: self.signup('小鹿'))
        call('couple/profile', 'PUT', dict(username='小鹿_A.1'), u['token'])
        self.assertEqual(u['record']['id'], login('小鹿_a.1', 'Garden-123')['record']['id'])
        for name in ['ab', '花🐻', '小 鹿', '.花园', '花'*33]:
            self.rejected(400, lambda: self.signup(name))

    def test_profile_is_scoped_and_username_changes_login(self):
        a, b, c = self.member(), self.member('male'), self.member()
        request = self.action(a, 'invite', uid=b['record']['id'])['outgoing']
        self.action(b, 'accept', requestId=request['id'])
        name = 'new' + secrets.token_hex(5)
        path = 'couple/profile'
        row = call(path, 'PUT', dict(username=name, gender='male', owner=c['record']['id']), a['token'])
        self.assertEqual(a['record']['id'], row['owner'])
        self.assertEqual('female', login(name, 'Garden-123')['record']['gender'])
        self.rejected(400, lambda: login(a['record']['username'], 'Garden-123'))
        self.rejected(409, lambda: call(path, 'PUT', dict(username=name), b['token']))
        view = 'collections/portraits/records/' + row['id']
        self.assertEqual(name, call(view, token=b['token'])['name'])
        self.rejected(404, lambda: call(view, token=c['token']))
        self.rejected(403, lambda: call(view, 'PATCH', dict(name='other'), b['token']))
        photo = [('avatar', 'face.jpg', 'image/jpeg', bytes.fromhex('ffd8ffe000104a46494600010100000100010000ffd9'))]
        row = call(path, 'PUT', dict(username=name), a['token'], photo)
        self.assertTrue(row['avatar'])
        self.assertEqual(row['avatar'], call(view, token=b['token'])['avatar'])
        path = f"files/portraits/{row['id']}/{row['avatar']}"
        self.rejected(404, lambda: call(path, raw=True))
        for user in (a, b, c):
            ticket = call('files/token', 'POST', {}, user['token'])['token']
            if user is c:
                self.rejected(404, lambda: call(path + '?token=' + ticket, raw=True))
            else:
                self.assertEqual(photo[0][-1], call(path + '?token=' + ticket, raw=True))

    def test_invite_and_registration_validation(self):
        for invalid in [dict(gender=''), dict(gender='other'), dict(inviteCode=''), dict(inviteCode='TEST-INVITE'), dict(passwordConfirm='mismatch'),
                        dict(password='short', passwordConfirm='short'), dict(username='bad name'),
                        dict(password='多'*25, passwordConfirm='多'*25)]:
            self.rejected(400, lambda: self.signup(**invalid))
        name = 'New.' + secrets.token_hex(4)
        fake = 'a'*15
        u = self.signup(' ' + name + ' ', space=fake, id=fake, gender='male', verified=True)
        record = u['record']
        self.assertNotEqual(fake, record['id'])
        self.assertFalse(record.get('space'))
        self.assertEqual('male', record['gender'])
        self.assertFalse(record.get('mustChange'))
        self.assertNotIn('password', record)
        self.assertNotIn('tokenKey', record)
        self.assertNotIn('inviteCode', record)
        self.assertEqual(name.lower(), record['username'])
        self.assertEqual(record['id'], login(name.lower(), 'Garden-123')['record']['id'])
        self.rejected(409, lambda: self.signup(name.lower()))
        self.rejected(403, lambda: call('collections/members/records', 'POST', dict(
            username='direct', password='Garden-123', passwordConfirm='Garden-123', displayName='x')))
        self.rejected(403, lambda: call('couple/period-preferences', 'PUT', dict(gender='female'), u['token']))
        self.rejected(403, lambda: self.action({'token': os.environ['COUPLE_TEST_OUTSIDER_TOKEN']}))

    def test_skip_relogin_confirm_and_isolation(self):
        a, b, c = self.member(), self.member('male'), self.member()
        aid, bid = a['record']['id'], b['record']['id']
        self.assertEqual('start', self.action(a)['stage'])
        self.assertEqual('skipped', self.action(a, 'skip')['stage'])
        a = login(a['record']['username'], 'Garden-123')
        self.assertEqual('skipped', a['record']['pairingStage'])
        self.rejected(400, lambda: self.action(a, 'invite', uid=aid))
        self.rejected(404, lambda: self.action(a, 'invite', uid='z'*15))
        outgoing = self.action(a, 'invite', uid=bid)['outgoing']
        self.assertEqual(outgoing, self.action(a, 'invite', uid=bid)['outgoing'])
        self.assertEqual(aid, self.action(b)['incoming'][0]['uid'])
        self.assertEqual([], self.action(c)['incoming'])
        self.rejected(403, lambda: call('collections/pair_requests/records', token=c['token']))
        for who in (a, c):
            self.rejected(404, lambda: self.action(who, 'accept', requestId=outgoing['id']))
        self.assertEqual([], call('collections/spaces/records', token=a['token'])['items'])
        space = self.action(b, 'accept', requestId=outgoing['id'])['space']
        self.assertTrue(space)
        self.assertEqual(space, self.action(a)['space'])
        for user in (a,b):
            self.assertEqual([space], [r['id'] for r in call('collections/spaces/records', token=user['token'])['items']])
            self.assertEqual(space, login(user['record']['username'], 'Garden-123')['record']['space'])
        self.rejected(409, lambda: self.action(b, 'invite', uid=c['record']['id']))
        self.rejected(409, lambda: self.action(c, 'invite', uid=bid))
        self.assertEqual([], call('collections/spaces/records', token=c['token'])['items'])
        msg = call('collections/messages/records', 'POST', dict(space=space, owner=aid, kind='text', body='hello'), a['token'])
        self.assertEqual('hello', call('collections/messages/records/' + msg['id'], token=b['token'])['body'])
        self.rejected(404, lambda: call('collections/messages/records/' + msg['id'], token=c['token']))

    def test_unpaired_access_and_reset(self):
        self.rejected(400, lambda: call('couple/register', 'POST', {}))
        self.rejected(401, lambda: call('couple/pairing'))
        self.rejected(401, lambda: call('couple/pairing', 'POST', dict(action='skip')))
        u = self.member()
        uid = u['record']['id']
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        own = 'collections/members/records/' + uid
        self.rejected(403, lambda: call(own, 'PATCH', dict(pairingStage='skipped'), u['token']))
        self.rejected(403, lambda: call('couple/letters', token=u['token']))
        self.assertEqual([], call('collections/messages/records', token=u['token'])['items'])
        temp = secrets.token_hex(12)
        call(own, 'PATCH', dict(mustChange=True, password=temp, passwordConfirm=temp), admin)
        token = login(u['record']['username'], temp)['token']
        self.rejected(403, lambda: call('couple/pairing', token=token))
        result = call('couple/password', 'POST', dict(oldPassword=temp, password='NewGarden-123'), token)
        self.assertEqual('start', call('couple/pairing', token=result['token'])['stage'])

    def test_cancel_decline_and_simultaneous_accept(self):
        a, b, c = self.member(), self.member(), self.member()
        def invite(user):
            return self.action(user, 'invite', uid=b['record']['id'])['outgoing']['id']
        first = invite(a)
        self.action(a, 'cancel', requestId=first)
        self.assertFalse(self.action(b)['incoming'])
        self.action(b, 'decline', requestId=invite(a))
        self.assertIsNone(self.action(a)['outgoing'])
        ids = [invite(a), invite(c)]
        def accept(rid):
            try:
                return self.action(b, 'accept', requestId=rid)['space']
            except HTTPError as err:
                self.assertIn(err.code, (404,409))
                return None
        with ThreadPoolExecutor(2) as pool:
            results = list(pool.map(accept, ids))
        self.assertEqual(1, sum(bool(x) for x in results))
        space = self.action(b)['space']
        states = [self.action(user) for user in (a,c)]
        self.assertEqual(1, sum(x['space'] == space for x in states))
        self.assertTrue(all(not x['outgoing'] for x in states))
