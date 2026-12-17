import hashlib
import json
import os
import secrets
import struct
import zlib
import subprocess
import sys
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


URL = os.environ.get('COUPLE_TEST_URL', 'http://127.0.0.1:8090')


PHOTO = bytes.fromhex('89504e470d0a1a0a0000000d4948445200000001000000010804000000b51c0c020000000b4944415478da6364f80f00010501012718e3660000000049454e44ae426082')
VIDEO_HEADER = bytes.fromhex('00000018667479706d703432000000006d70343269736f6d')


def call(path, method='GET', body=None, token=None, files=None, raw=False):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token
    data = json.dumps(body).encode() if body is not None else None
    if files:
        boundary = secrets.token_hex(16)
        headers['Content-Type'] = 'multipart/form-data; boundary=' + boundary
        parts = [f'--{boundary}\r\nContent-Disposition: form-data; name="@jsonPayload"\r\n\r\n'.encode() + data + b'\r\n']
        for field, name, mime, content in files:
            parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{field}"; filename="{name}"\r\nContent-Type: {mime}\r\n\r\n'.encode())
            parts.extend(content if isinstance(content, tuple) else (content,))
            parts.append(b'\r\n')
        parts.append(f'--{boundary}--\r\n'.encode())
        # urllib streams an iterable of bytes. Avoid joining multiple copies of large files.
        headers['Content-Length'] = str(sum(map(len, parts)))
        data = parts
    with urlopen(Request(URL + '/api/' + path, data, headers, method=method), timeout=10) as response:
        if raw:
            return response.read()
        return json.load(response) if response.status != 204 else None


def login(email, password):
    return call('collections/members/auth-with-password', 'POST', {'identity': email, 'password': password})


class PrivateSpaceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary_sessions = []
        for key in ('A', 'B'):
            email = os.environ[f'COUPLE_TEST_{key}_EMAIL']
            temporary = os.environ[f'COUPLE_TEST_{key}_PASSWORD']
            session = login(email, temporary)
            before = call('collections/spaces/records', token=session['token'])['items']
            cls.temporary_sessions.append((email, temporary, session['record']['mustChange'], before))
            changed = call('couple/password', 'POST', {'oldPassword': temporary, 'password': temporary + '-permanent'}, session['token'])
            assert call('collections/spaces/records', token=changed['token'])['items']
            call('couple/period-preferences', 'PUT', dict(gender='female' if key == 'A' else 'male'), changed['token'])

    def rejected(self, status, action):
        with self.assertRaises(HTTPError) as failure:
            action()
        with failure.exception as response:
            self.assertEqual(status, response.code, response.read().decode())

    def test_cloud_attachment_boundaries(self):
        user = self.members()[0]
        owner = user['record']['id']
        base = dict(owner=owner, space=user['record']['space'], id=secrets.token_hex(8)[:15])
        token = user['token']
        album = 'collections/album/records'
        self.rejected(404, lambda: call('internal/cloud-link', 'POST', {}, token))
        self.rejected(400, lambda: call(album, 'POST', base, token))
        ref = dict(id='a' * 32, ext='jpg', tile='b' * 32, preview='c' * 32)
        for invalid in [dict(ref, ext='exe'), dict(ref, preview=ref['tile']),
                        dict(ref, tile='../photo.jpg'), dict(ref, url='invalid')]:
            self.rejected(400, lambda: call(album, 'POST', base | {'cloudMedia': [invalid]}, token))
        self.rejected(400, lambda: call('collections/messages/records', 'POST',
                      base | dict(kind='voice', cloudMedia=[ref]), token))
        self.rejected(400, lambda: call('collections/journals/records', 'POST',
                      base | dict(cloudMedia=[ref] * 7), token))
        if not os.environ.get('MEDIA_BRIDGE_KEY'):
            self.rejected(503, lambda: call(album, 'POST', base | {'cloudMedia': [ref]}, token))

    @unittest.skipUnless(os.environ.get('ALBUM_MOCK_BRIDGE'), 'run motion_test.py with the test bridge')
    def test_motion_photo(self):
        a, b = self.members()
        token, other = a['token'], b['token']
        space = a['record']['space']
        route = 'collections/album/records'
        row_id = secrets.token_hex(8)[:15]
        ref = dict(id='a'*32, ext='jpg', tile='b'*32, preview='c'*32)
        motion = dict(v=1, source='pair', video=dict(id='d'*32, ext='mov'), hasAudio=True, durationMs=1200)
        body = dict(owner=a['record']['id'], space=space, id=row_id, cloudMedia=[ref],
                    contentKey=secrets.token_hex(32), motion=motion)
        self.assertEqual(call('couple/album-motion', token=token)['version'], 1)
        for invalid in [dict(motion, hasAudio='true'), dict(motion, video=dict(id=ref['tile'], ext='mp4')),
                        dict(motion, video=dict(id='e'*32, ext='mov')), dict(motion, extra=True)]:
            self.rejected(400, lambda: call(route, 'POST', dict(body, motion=invalid), token))
        created = call(route, 'POST', body, token)
        path = route + '/' + row_id
        revision = 'couple/album-motion/' + row_id
        self.assertEqual(created['motion'], motion)
        self.assertEqual(call(path, token=other)['motion'], motion)
        self.rejected(400, lambda: call(route, 'POST', dict(body, id=secrets.token_hex(8)[:15]), token))
        self.rejected(404, lambda: call(path, token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))

        def linked(oid):
            data = json.dumps(dict(space=space, binding='album/'+row_id, object=oid)).encode()
            headers = {'Content-Type': 'application/json', 'X-Media-Bridge': os.environ['MEDIA_BRIDGE_KEY']}
            with urlopen(Request(URL+'/api/internal/cloud-link', data, headers), timeout=3) as res:
                return json.load(res)['linked']

        self.assertTrue(linked(motion['video']['id']))
        still = dict(expectedRevision=0, cloudMedia=[dict(ref, id='f'*32)], motion=None,
                     contentKey=secrets.token_hex(32))
        self.rejected(403, lambda: call(revision, 'PUT', still, other))
        result = call(revision, 'PUT', still, token)
        self.assertEqual(result['mediaRevision'], 1)
        self.assertFalse(linked(motion['video']['id']))
        self.assertTrue(linked('f'*32))
        self.rejected(409, lambda: call(revision, 'PUT', still, token))
        call(path, 'DELETE', token=token)
        self.assertFalse(linked('f'*32))
        legacy = call(route, 'POST', dict(owner=a['record']['id'], space=space),
                      token, [('photo', 'picture.png', 'image/png', PHOTO)])
        legacy_id = legacy['id']
        scan = 'couple/album-motion/' + legacy_id + '/scan'
        self.rejected(403, lambda: call(scan, 'POST', {}, other))
        self.assertEqual('claimed', call(scan, 'POST', {}, token)['state'])
        self.assertEqual('busy', call(scan, 'POST', {}, token)['state'])
        embedded = dict(still, motion=dict(motion, source='embedded', video=dict(id='d'*32, ext='mp4')))
        migrated = call('couple/album-motion/' + legacy_id, 'PUT', embedded, token)
        self.assertEqual(migrated['id'], legacy_id)
        self.assertEqual(migrated['mediaRevision'], 1)
        self.assertFalse(migrated['photo'])
        self.assertEqual('done', call(scan, 'POST', {}, token)['state'])
        call(route+'/'+legacy_id, 'DELETE', token=token)

    def test_large_photos(self):
        user = self.members()[0]
        fields = dict(owner=user['record']['id'], space=user['record']['space'])
        large_photo = (PHOTO,) + (bytes(64 * 1024),) * (21 * 16)
        for kind, key in [('journals', 'photos'), ('album', 'photo')]:
            path = 'collections/' + kind + '/records'
            item = call(path, 'POST', fields, user['token'], [(key, 'large.png', 'image/png', large_photo)])
            self.assertTrue(item[key])
            call(path + '/' + item['id'], 'DELETE', token=user['token'])

    def test_first_password_changes_unlock_shared_space(self):
        for email, temporary, must_change, before in self.temporary_sessions:
            self.assertTrue(must_change)
            self.assertEqual([], before)
            self.rejected(400, lambda: login(email, temporary))
        spaces = [call('collections/spaces/records', token=s['token'])['items'] for s in self.members()]
        self.assertEqual(1, len(spaces[0]))
        self.assertEqual(spaces[0], spaces[1])
        self.assertEqual([], call('collections/spaces/records')['items'])

    def test_username_identity_works_without_an_email(self):
        route = 'collections/members/records'
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        password = secrets.token_hex(12)
        fields = {'username': 'login-qa', 'displayName': 'Login QA', 'password': password, 'passwordConfirm': password}
        member = call(route, 'POST', fields, admin)
        try:
            self.assertEqual(member['id'], login('login-qa', password)['record']['id'])
            self.rejected(400, lambda: call(route, 'POST', fields, admin))
        finally:
            call(f"{route}/{member['id']}", 'DELETE', token=admin)

    def test_period_preferences_follow_first_password_change_and_persist_per_member(self):
        route = 'couple/period-preferences'
        female, male = self.members()
        for account, gender, mode in [(female, 'female', 'complete'), (male, 'male', 'care')]:
            self.assertEqual(gender, account['record']['gender'])
            self.assertEqual(mode, account['record']['periodMode'])
            self.rejected(403, lambda: call(route, 'PUT', dict(gender='male' if gender == 'female' else 'female'), account['token']))
            self.rejected(403, lambda: call(route, 'PUT', dict(periodMode='care' if mode == 'complete' else 'complete'), account['token']))
        self.rejected(403, lambda: call('collections/members/records/' + male['record']['id'], token=female['token']))

    def test_read_recall_and_repeated_submission(self):
        first, second = self.members()
        space = first['record']['space']
        a, b = first['token'], second['token']
        a_id, b_id = first['record']['id'], second['record']['id']
        path = 'collections/messages/records'
        client_id = secrets.token_hex(8)[:15]
        message = {'id': client_id, 'owner': a_id, 'space': space, 'kind': 'text', 'body': '见面啦'}
        older = call(path, 'POST', {'owner': a_id, 'space': space, 'kind': 'text', 'body': '先发的一条'}, a)
        original = call(path, 'POST', message, a)
        self.rejected(400, lambda: call(path, 'POST', message, a))
        self.assertEqual(original, call(f'{path}/{client_id}', token=b))
        self.assertEqual([], call('collections/receipts/records', token=a)['items'])
        call('couple/read', 'POST', {'ids': [client_id]}, b)
        call('couple/read', 'POST', {'ids': [client_id]}, b)
        receipts = call('collections/receipts/records', token=a)['items']
        self.assertEqual([(b_id, client_id)], [(row['owner'], row['message']) for row in receipts])
        call('couple/read', 'POST', {'ids': [older['id']]}, b)
        self.assertEqual(2, len(call('collections/receipts/records', token=a)['items']))
        reply = call(path, 'POST', {'owner': b_id, 'space': space, 'kind': 'text', 'body': '好', 'reply': client_id}, b)
        self.rejected(403, lambda: call(f'couple/recall/{client_id}', 'POST', {}, b))
        call(f'couple/recall/{client_id}', 'POST', {}, a)
        call(f'couple/recall/{client_id}', 'POST', {}, a)
        recalled = call(f'{path}/{client_id}', token=b)
        self.assertTrue(recalled['recalled'])
        self.assertEqual('', recalled['body'])
        self.assertEqual(client_id, call(f'{path}/{reply["id"]}', token=a)['reply'])

    def test_reactions_are_owned_and_removed_on_recall(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        a_id, b_id = first['record']['id'], second['record']['id']
        path = 'collections/messages/records'
        message = call(path, 'POST', {
            'owner': a_id, 'space': first['record']['space'], 'kind': 'text',
            'body': '喜欢这条', 'reactions': {b_id: '❤️'},
        }, a)
        self.assertFalse(message['reactions'])
        route = f'couple/reaction/{message["id"]}'
        item = f'{path}/{message["id"]}'
        change = lambda token, emoji: call(route, 'PUT', {'emoji': emoji}, token)
        self.rejected(401, lambda: change(None, '❤️'))
        self.rejected(403, lambda: change(os.environ['COUPLE_TEST_OUTSIDER_TOKEN'], '❤️'))
        self.rejected(400, lambda: change(a, '🙃'))
        with ThreadPoolExecutor(max_workers=2) as pool:
            for result in (pool.submit(change, a, '❤️'), pool.submit(change, b, '❤️')):
                self.assertEqual(message['id'], result.result()['id'])
        self.assertEqual({a_id: '❤️', b_id: '❤️'}, call(item, token=b)['reactions'])
        self.assertEqual({a_id: '❤️', b_id: '😂'}, change(b, '😂')['reactions'])
        self.assertEqual({b_id: '😂'}, change(a, '')['reactions'])
        self.assertEqual({b_id: '😂'}, change(a, '')['reactions'])
        call(f'couple/recall/{message["id"]}', 'POST', {}, a)
        self.assertFalse(call(item, token=b)['reactions'])
        self.rejected(400, lambda: change(b, '👍'))

    def test_reset_invalidates_one_account_and_keeps_the_space(self):
        first, second = self.members()
        email = os.environ['COUPLE_TEST_A_EMAIL']
        permanent = os.environ['COUPLE_TEST_A_PASSWORD'] + '-permanent'
        replacement = secrets.token_hex(16)
        path = 'collections/members/records/' + first['record']['id']
        call(path, 'PATCH', {'mustChange': True, 'password': replacement, 'passwordConfirm': replacement},
             os.environ['COUPLE_TEST_ADMIN_TOKEN'])
        self.rejected(400, lambda: login(email, permanent))
        self.rejected(401, lambda: call('collections/members/auth-refresh', 'POST', {}, first['token']))
        session = login(email, replacement)
        self.assertTrue(session['record']['mustChange'])
        self.assertEqual([], call('collections/spaces/records', token=session['token'])['items'])
        changed = call('couple/password', 'POST', {'oldPassword': replacement, 'password': permanent}, session['token'])
        first_spaces = call('collections/spaces/records', token=changed['token'])['items']
        self.assertEqual(first_spaces, call('collections/spaces/records', token=second['token'])['items'])
        self.assertEqual(first['record']['space'], first_spaces[0]['id'])

    def test_share_keeps_one_original_and_recall_clears_the_memory(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        a_id, b_id = first['record']['id'], second['record']['id']
        space = first['record']['space']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        messages = 'collections/messages/records'
        photo = [('media', 'day.png', 'image/png', PHOTO)]
        share = {'space': space, 'owner': a_id, 'kind': 'share'}
        self.rejected(400, lambda: call(messages, 'POST', share, a))
        text = call(messages, 'POST', share | {'body': '想到你了'}, a)
        self.assertEqual('想到你了', text['body'])
        self.assertEqual('', text['media'])
        image = call(messages, 'POST', share, a, photo)
        self.assertEqual('', image['body'])
        self.assertTrue(image['media'])
        original = call(messages, 'POST', share | {'body': '看这只猫', 'keptBy': b_id,
                                                 'keptAt': '2026-01-01 12:00:00.000Z'}, a, photo)
        self.assertEqual('', original['keptBy'])
        self.assertEqual('', original['keptAt'])
        self.assertEqual('看这只猫', original['body'])
        message_id = original['id']
        item = f'{messages}/{message_id}'
        keep = f'couple/share/{message_id}/keep'
        self.assertEqual(original, call(item, token=b))
        self.rejected(401, lambda: call(keep, 'PUT', {}))
        self.rejected(403, lambda: call(keep, 'PUT', {}, outsider))
        self.rejected(403, lambda: call(item, 'PATCH', {'keptBy': b_id}, a))
        reply = call(messages, 'POST', {'space': space, 'owner': b_id, 'kind': 'text', 'reply': message_id, 'body': '像我们家的'}, b)
        self.assertEqual(message_id, call(f'{messages}/{reply["id"]}', token=a)['reply'])
        self.rejected(404, lambda: call(f'couple/share/{reply["id"]}/keep', 'PUT', {}, b))
        with ThreadPoolExecutor(2) as workers:
            kept_by_a, kept_by_b = workers.map(lambda token: call(keep, 'PUT', {}, token), (a, b))
        self.assertEqual(kept_by_a, kept_by_b)
        self.assertEqual(message_id, kept_by_a['id'])
        self.assertTrue(kept_by_a['keptAt'])
        self.assertEqual(original['media'], kept_by_a['media'])
        keeper, other = (a, b) if kept_by_a['keptBy'] == a_id else (b, a)
        self.rejected(403, lambda: call(keep, 'DELETE', token=other))
        removed = call(keep, 'DELETE', token=keeper)
        self.assertEqual('', removed['keptBy'])
        self.assertEqual('', removed['keptAt'])
        self.assertEqual(original['body'], removed['body'])
        self.assertEqual(original['media'], removed['media'])
        self.assertEqual(b_id, call(keep, 'PUT', {}, b)['keptBy'])
        self.assertEqual(b_id, call(item, token=a)['keptBy'])
        token = call('files/token', 'POST', {}, b)['token']
        original_file = f'files/messages/{message_id}/{original["media"]}?token={token}'
        self.assertEqual(PHOTO, call(original_file, raw=True))
        call(f'couple/recall/{message_id}', 'POST', {}, a)
        recalled = call(item, token=b)
        self.assertTrue(recalled['recalled'])
        self.assertEqual(['', '', '', ''], [recalled[field] for field in ('keptBy', 'keptAt', 'body', 'media')])
        self.rejected(404, lambda: call(keep, 'PUT', {}, b))
        self.rejected(404, lambda: call(original_file, raw=True))

    def test_shared_records_protect_originals_and_preserve_author_controls(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        space = first['record']['space']
        a_id = first['record']['id']
        owned = {'owner': a_id, 'space': space}
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        for collection, field, body in [('messages', 'media', {'kind': 'image'}), ('journals', 'photos', {'body': '春天'}), ('album', 'photo', {})]:
            with self.subTest(collection=collection):
                path = 'collections/' + collection + '/records'
                record = call(path, 'POST', owned | body, a, [(field, 'original.png', 'image/png', PHOTO)])
                name = record[field][0] if isinstance(record[field], list) else record[field]
                route = f'files/{collection}/{record["id"]}/{name}'
                item = f'{path}/{record["id"]}'
                self.assertEqual(record, call(item, token=b))
                self.rejected(404, lambda: call(item, token=outsider))
                self.rejected(404, lambda: call(route, raw=True))
                foreign_token = call('files/token', 'POST', {}, outsider)['token']
                self.rejected(404, lambda: call(f'{route}?token={foreign_token}', raw=True))
                file_token = call('files/token', 'POST', {}, b)['token']
                media = f'{route}?token={file_token}'
                self.assertEqual(PHOTO, call(media, raw=True))
                if collection == 'album':
                    for size in ('480x480f', '1280x1280f'):
                        with urlopen(URL + '/api/' + media + '&thumb=' + size) as thumb:
                            self.assertIn(size + '_', thumb.headers['Content-Disposition'])
                            self.assertTrue(thumb.read())
                    self.rejected(400, lambda: call(media + '&thumb=777x777', raw=True))
                    self.rejected(404, lambda: call(route + '?thumb=480x480f', raw=True))
                if collection == 'messages':
                    call(f'couple/recall/{record["id"]}', 'POST', {}, a)
                else:
                    self.rejected(404, lambda: call(item, 'DELETE', token=b))
                    if collection == 'journals':
                        updated = call(item, 'PATCH', {'body': '更新', 'photos-': [name]}, a,
                                       [('photos+', 'next.png', 'image/png', PHOTO)])
                        self.assertEqual('更新', updated['body'])
                        self.assertEqual(1, len(updated['photos']))
                        self.assertNotEqual(name, updated['photos'][0])
                    call(item, 'DELETE', token=a)
                self.rejected(404, lambda: call(media, raw=True))

    def test_shared_photo_books(self):
        a, b = self.members()
        base = dict(space=a['record']['space'], owner=a['record']['id'])
        books, media = 'collections/photo_books/records', 'collections/album/records'
        image = [('photo', 'photo.png', 'image/png', PHOTO)]
        row = call(media, 'POST', base, a['token'], image)
        name = 'Our trip'
        book = call(books, 'POST', dict(base, name=name, photos=[row['id']]), a['token'])
        item = books + '/' + book['id']
        fav = call(books, 'POST', dict(base, name='Favorites', favorite=True, photos=[row['id']]), a['token'])
        journal = call('collections/journals/records', 'POST', dict(base, body='Travel', day='2026-05-24', place='Kyoto'), a['token'])
        try:
            self.assertEqual('2026-05-24', journal['day'])
            self.assertEqual('Kyoto', journal['place'])
            self.rejected(400, lambda: call(books, 'POST', dict(base, name=' Our trip '), a['token']))
            self.rejected(404, lambda: call(item, 'PATCH', dict(owner=b['record']['id']), b['token']))
            self.rejected(404, lambda: call(item, 'PATCH', dict(favorite=True), a['token']))
            admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
            other = call('collections/spaces/records', 'POST', {}, admin)
            foreign = call(media, 'POST', dict(base, space=other['id']), admin, image)
            try:
                self.rejected(400, lambda: call(item, 'PATCH', {'photos+': [foreign['id']]}, a['token']))
            finally:
                call(media + '/' + foreign['id'], 'DELETE', token=admin)
                call('collections/spaces/records/' + other['id'], 'DELETE', token=admin)
            self.rejected(400, lambda: call('collections/journals/records/' + journal['id'], 'PATCH',
                                            dict(day='2026-02-30'), a['token']))
            self.assertEqual(book['photos'], call(item, token=b['token'])['photos'])
            self.rejected(404, lambda: call(books + '/' + fav['id'], token=b['token']))
            self.rejected(404, lambda: call(item, token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))
            self.rejected(404, lambda: call(item, 'PATCH', dict(name='Changed'), b['token']))
            self.rejected(404, lambda: call(item, 'DELETE', token=b['token']))
            self.assertFalse(call(item, 'PATCH', {'photos-': [row['id']]}, b['token'])['photos'])
            self.assertEqual([row['id']], call(item, 'PATCH', {'photos+': [row['id']]}, b['token'])['photos'])
            self.rejected(400, lambda: call(item, 'PATCH', {'photos+': ['notavaliditem00']}, a['token']))
            self.assertEqual('Weekend', call(item, 'PATCH', dict(name='Weekend'), a['token'])['name'])
            call(item, 'DELETE', token=a['token'])
            self.assertEqual(row['id'], call(media + '/' + row['id'], token=b['token'])['id'])
        finally:
            call('collections/journals/records/' + journal['id'], 'DELETE', token=a['token'])
            call(media + '/' + row['id'], 'DELETE', token=a['token'])
            self.assertFalse(call(books + '/' + fav['id'], token=a['token'])['photos'])
            call(books + '/' + fav['id'], 'DELETE', token=a['token'])

    def test_journal_can_contain_only_photos(self):
        author, partner = self.members()
        path = 'collections/journals/records'
        body = {'owner': author['record']['id'], 'space': author['record']['space'], 'body': ''}
        image = ('photo.png', 'image/png', PHOTO)
        self.rejected(400, lambda: call(path, 'POST', body, author['token']))
        journal = call(path, 'POST', body, author['token'], [('photos', *image)])
        item = f"{path}/{journal['id']}"
        try:
            self.assertEqual('', journal['body'])
            self.assertEqual(1, len(journal['photos']))
            media_token = call('files/token', 'POST', {}, partner['token'])['token']
            photo = journal['photos'][0]
            self.assertEqual(PHOTO, call(f"files/journals/{journal['id']}/{photo}?token={media_token}", raw=True))
            updated = call(item, 'PATCH', {'body': '', 'photos-': [photo]}, author['token'], [('photos+', *image)])
            self.assertEqual('', updated['body'])
            self.assertEqual(1, len(updated['photos']))
            self.assertNotEqual(photo, updated['photos'][0])
            self.rejected(400, lambda: call(item, 'PATCH', {'photos-': updated['photos']}, author['token']))
        finally:
            call(item, 'DELETE', token=author['token'])

    def test_shared_cover_is_private_and_independent_of_date(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        space = first['record']['space']
        path = f'collections/spaces/records/{space}'
        before = call(path, token=a)['started']
        file = [('cover', 'cover.png', 'image/png', PHOTO)]
        self.rejected(400, lambda: call(path, 'PATCH', {'started': ''}, a))
        self.rejected(400, lambda: call(path, 'PATCH', {'started': '2025-02-30'}, a))
        self.rejected(404, lambda: call(path, 'PATCH', {}, outsider, file))
        self.rejected(400, lambda: call(path, 'PATCH', {}, a, [('cover', 'clip.mp4', 'video/mp4', VIDEO_HEADER)]))
        name = call(path, 'PATCH', {}, a, file)['cover']
        try:
            self.assertTrue(name)
            self.assertEqual(name, call(path, token=b)['cover'])
            self.assertEqual(before, call(path, token=b)['started'])
            url = f'files/spaces/{space}/{name}'
            self.rejected(404, lambda: call(url, raw=True))
            other = call('files/token', 'POST', {}, outsider)['token']
            self.rejected(404, lambda: call(url + '?token=' + other, raw=True))
            token = call('files/token', 'POST', {}, b)['token']
            self.assertEqual(PHOTO, call(url + '?token=' + token, raw=True))
            self.assertEqual(name, call(path, 'PATCH', {'started': '2025-07-04'}, b)['cover'])
            replacement = call(path, 'PATCH', {}, b, file)
            self.assertNotEqual(name, replacement['cover'])
            self.assertEqual('2025-07-04', replacement['started'])
            self.assertEqual(replacement['cover'], call(path, token=a)['cover'])
        finally:
            call(path, 'PATCH', {'cover': ''}, b)
        self.assertFalse(call(path, token=a)['cover'])
        self.assertEqual('2025-07-04', call(path, token=a)['started'])

    def test_start_day_and_special_dates_are_shared(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        space = first['record']['space']
        space_path = f'collections/spaces/records/{space}'
        call(space_path, 'PATCH', {'started': '2024-05-20'}, a)
        self.assertEqual('2024-05-20', call(space_path, token=b)['started'])
        dates = 'collections/dates/records'
        birthday = {'space': space, 'title': '生日', 'kind': 'birthday', 'day': '2024-02-29'}
        self.rejected(400, lambda: call(dates, 'POST', birthday | {'day': '2025-02-29'}, a))
        date = call(dates, 'POST', birthday, a)
        item = f'{dates}/{date["id"]}'
        call(item, 'PATCH', {'title': '我的生日'}, b)
        self.assertEqual('我的生日', call(item, token=a)['title'])
        call(item, 'DELETE', token=b)
        self.rejected(404, lambda: call(item, token=a))

    def test_p1_checklist_is_shared_and_private(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        path = 'collections/checklist/records'
        data = {'space': first['record']['space'], 'title': '  Pack a picnic  '}
        row = call(path, 'POST', data, a)
        item = path + '/' + row['id']
        try:
            self.assertEqual('Pack a picnic', call(item, token=b)['title'])
            self.assertEqual([], call(path)['items'])
            self.assertEqual([], call(path, token=outsider)['items'])
            self.rejected(404, lambda: call(item, 'PATCH', {'title': 'Other'}, outsider))
            self.rejected(400, lambda: call(path, 'POST', data | {'title': '  '}, a))
            updated = call(item, 'PATCH', {'title': 'Go for a picnic', 'completed': True}, b)
            self.assertEqual(row['created'], updated['created'])
            self.assertEqual(updated, call(item, token=a))
            call(item, 'DELETE', token=b)
            self.rejected(404, lambda: call(item, token=a))
        finally:
            if call(path, token=a)['items']:
                try:
                    call(item, 'DELETE', token=a)
                except HTTPError as error:
                    if error.code != 404:
                        raise

    def test_p1_mood_is_current_and_owned_by_the_publisher(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        now = datetime.now(timezone(timedelta(hours=8)))
        day = now.date().isoformat()
        yesterday = (now.date() - timedelta(days=1)).isoformat()
        path = 'collections/moods/records'
        route = 'couple/mood'
        payload = {'day': day, 'mood': 'calm', 'status': '🙂' * 60}
        try:
            self.rejected(400, lambda: call(route, 'PUT', payload | {'day': yesterday}, a))
            self.rejected(400, lambda: call(route, 'PUT', payload | {'status': 'x' * 61}, a))
            row = call(route, 'PUT', payload, a)
            item = path + '/' + row['id']
            self.assertEqual(payload['status'], call(item, token=b)['status'])
            self.assertEqual([], call(path, token=outsider)['items'])
            self.rejected(403, lambda: call(item, 'PATCH', {'mood': 'sad'}, b))
            self.rejected(403, lambda: call(item, 'DELETE', token=b))
            after = call(route, 'PUT', payload | {'mood': 'happy', 'status': ''}, a)
            self.assertEqual(row['id'], after['id'])
            self.assertEqual('happy', call(item, token=b)['mood'])
            call(route, 'PUT', payload | {'mood': 'miss', 'status': ''}, b)
            self.assertEqual(2, len(call(path, token=a)['items']))
            admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
            call(item, 'PATCH', {'day': yesterday, 'expires': '2020-01-01 00:00:00.000Z'}, admin)
            self.rejected(404, lambda: call(item, token=b))
            self.assertEqual(1, len(call(path, token=b)['items']))
            call(route, 'PUT', payload, a)
        finally:
            for token in (a, b):
                call(f'{route}/{day}', 'DELETE', token=token)
        self.assertEqual([], call(path, token=b)['items'])

    def test_p1_template_is_unique_until_deleted(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        path = 'collections/checklist/records'
        data = {'space': first['record']['space'], 'title': 'Try a picnic', 'template': 'outside-07'}

        def add(token):
            try:
                return call(path, 'POST', data, token)
            except HTTPError as error:
                with error:
                    self.assertEqual(400, error.code, error.read().decode())
                return None

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(add, (a, b)))
        self.assertEqual(1, sum(row is not None for row in results))
        matches = [row for row in call(path, token=b)['items'] if row.get('template') == data['template']]
        self.assertEqual(1, len(matches))
        item = path + '/' + matches[0]['id']
        call(item, 'PATCH', {'title': 'Picnic together'}, b)
        self.rejected(404, lambda: call(item, 'PATCH', {'template': ''}, a))
        self.assertIsNone(add(a))
        call(item, 'DELETE', token=b)
        recreated = add(a)
        self.assertIsNotNone(recreated)
        call(path + '/' + recreated['id'], 'DELETE', token=a)

    def test_continuous_location_keeps_last_fix_across_hourly_updates(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/location'
        item = f'{route}/{secrets.token_hex(8)[:15]}'
        fix = dict(latitude=31.22, longitude=121.4, accuracy=30, approximate=False, age=29400)
        try:
            started = call(item, 'POST', dict(continuous=True), a)
            self.assertEqual({'continuous': True}, started)
            self.rejected(400, lambda: call(item, 'PUT', fix | {'age': 60000}, a))
            call(item, 'PUT', fix, a)
            time.sleep(0.75)
            self.assertEqual(started, call(item, 'POST', dict(continuous=True), a))
            peer = call(route, token=b)
            self.assertTrue(peer['continuous'])
            self.assertGreater(peer['validFor'], 3600000)
            self.assertGreaterEqual(peer['point']['age'], 30000)
            self.assertEqual(fix['longitude'], peer['point']['longitude'])
            call(item, 'PUT', fix | {'age': 0, 'longitude': 122.5}, a)
            self.assertEqual(122.5, call(route, token=b)['point']['longitude'])
        finally:
            call(item, 'DELETE', token=a)
        self.assertEqual({'sharing': False}, call(route, token=b))
        self.rejected(409, lambda: call(item, 'POST', dict(continuous=True), a))

    def test_p1_location_updates_expire_and_a_stopped_share_cannot_resume(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        route = 'couple/location'
        item = f'{route}/{secrets.token_hex(8)[:15]}'
        stopped_early = f'{route}/{secrets.token_hex(8)[:15]}'
        fix = {'latitude': 31.24, 'longitude': 121.49, 'accuracy': 950, 'approximate': True, 'age': 0}
        self.rejected(401, lambda: call(route))
        self.rejected(403, lambda: call(route, token=outsider))
        self.assertEqual({'sharing': False}, call(route, token=b))
        try:
            self.assertLessEqual(call(item, 'POST', {}, a)['remaining'], 1_800_000)
            self.rejected(409, lambda: call(item, 'PUT', fix, b))
            self.rejected(400, lambda: call(item, 'PUT', fix | {'latitude': 92}, a))
            call(item, 'PUT', fix | {'age': 29_400}, a)
            point = call(route, token=b)['point']
            self.assertTrue(point['approximate'])
            self.assertEqual(fix['latitude'], point['latitude'])
            time.sleep(0.7)
            self.assertIsNone(call(route, token=b)['point'])
            call(item, 'PUT', fix | {'longitude': 121.51}, a)
            self.assertEqual(121.51, call(route, token=b)['point']['longitude'])
            call(item, 'DELETE', token=b)
            self.assertTrue(call(route, token=b)['sharing'])
        finally:
            call(item, 'DELETE', token=a)
        self.assertEqual({'sharing': False}, call(route, token=b))
        self.rejected(409, lambda: call(item, 'PUT', fix, a))
        call(stopped_early, 'DELETE', token=a)
        self.rejected(409, lambda: call(stopped_early, 'POST', {}, a))

    def test_p2_location_exchange_reveals_points_only_after_both_submit(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        message = secrets.token_hex(8)[:15]
        route = f'couple/location-exchange/{message}'
        first_fix = dict(latitude=31.24, longitude=121.49, accuracy=950, approximate=True, age=0)
        second_fix = dict(latitude=31.27, longitude=121.52, accuracy=12, approximate=False, age=0)
        self.assertEqual('waiting', call(route, 'POST', first_fix, a)['state'])
        self.assertEqual({'state': 'waiting'}, call(route, token=b))
        self.rejected(401, lambda: call(route))
        self.rejected(403, lambda: call(route, token=outsider))
        self.rejected(403, lambda: call(route, 'DELETE', token=b))
        self.rejected(400, lambda: call(route, 'PUT', second_fix | {'latitude': 91}, b))
        self.assertEqual('waiting', call(route, 'POST', second_fix, a)['state'])
        self.assertEqual('unlocked', call(route, 'PUT', second_fix, b)['state'])
        call(route, 'PUT', second_fix | {'longitude': 120.01}, b)
        self.assertEqual(121.52, call(route, token=a)['point']['longitude'])
        self.assertEqual(121.49, call(route, token=b)['point']['longitude'])
        self.assertTrue(call(route, token=b)['point']['approximate'])
        self.rejected(409, lambda: call(route, 'DELETE', token=a))
        chat = call(f'collections/messages/records/{message}', token=b)
        self.assertEqual('location_exchange', chat['kind'])
        self.assertEqual('', chat['body'])
        self.assertNotIn('point', chat)

    def test_p2_location_exchange_withdrawal_and_expiry_remove_access(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        fix = dict(latitude=31.24, longitude=121.49, accuracy=950, approximate=True, age=0)
        withdrawn_id, expired_id = (secrets.token_hex(8)[:15] for _ in range(2))
        withdrawn = f'couple/location-exchange/{withdrawn_id}'
        expired = f'couple/location-exchange/{expired_id}'
        for route in (withdrawn, expired):
            call(route, 'POST', fix, a)
        self.assertEqual({'state': 'withdrawn'}, call(withdrawn, 'DELETE', token=a))
        self.assertEqual({'state': 'withdrawn'}, call(withdrawn, 'PUT', fix, b))
        self.assertEqual({'state': 'withdrawn'}, call(withdrawn, 'POST', fix, a))
        call(expired, 'PUT', fix, b)
        self.rejected(403, lambda: call(f'collections/exchange_points/records/{expired_id}', token=b))
        call(f'collections/exchange_points/records/{expired_id}', 'PATCH', {'expires': int(time.time() * 1000) - 1}, admin)
        self.assertEqual({'state': 'expired'}, call(expired, token=a))
        self.assertEqual({'state': 'expired'}, call(expired, token=b))
        self.rejected(404, lambda: call(f'collections/exchange_points/records/{expired_id}', token=admin))
        chat = call(f'collections/messages/records/{expired_id}', token=b)
        self.assertEqual('expired', chat['locationState'])
        self.assertEqual('', chat['body'])

    @staticmethod
    def members():
        return [login(os.environ[f'COUPLE_TEST_{key}_EMAIL'], os.environ[f'COUPLE_TEST_{key}_PASSWORD'] + '-permanent') for key in ('A', 'B')]

    def test_shared_calendar_event_revisions_and_space_privacy(self):
        a, b = [session['token'] for session in self.members()]
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        event = 'calendar' + secrets.token_hex(4)[:7]
        route = f'couple/shared-events/{event}'
        records = 'collections/shared_events/records'
        fields = dict(title='Weekend trip', startDay='2026-12-12', endDay='2026-12-13',
                      startTime='09:00', endTime='18:00', zone='Asia/Shanghai', place='', notes='',
                      mutation=secrets.token_hex(8)[:15], revision=0)
        self.rejected(403, lambda: call(route, 'PUT', fields, outsider))
        self.rejected(400, lambda: call(route, 'PUT', fields | {'endDay': '2026-12-11'}, a))
        self.rejected(400, lambda: call(route, 'PUT', fields | {'startTime': '24:00'}, a))
        first = call(route, 'PUT', fields, a)
        self.assertEqual(first, call(route, 'PUT', fields, a))
        self.assertEqual(first, call(f'{records}/{event}', token=b))
        self.assertNotIn('mutation', first)
        self.rejected(403, lambda: call(f'{records}/{event}', 'PATCH', {'title': 'Bypass revision'}, b))
        choices = [fields | {'revision': 1, 'mutation': secrets.token_hex(8)[:15], 'title': title}
                   for title in ('New time', 'New place')]

        def edit(token, choice):
            try:
                return 200, call(route, 'PUT', choice, token)
            except HTTPError as failure:
                with failure:
                    return failure.code, json.load(failure)

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(edit, (a, b), choices))
        self.assertEqual([200, 409], sorted(status for status, _ in results))
        winner = next(row for status, row in results if status == 200)
        self.assertEqual(winner, next(row for status, row in results if status == 409)['current'])
        self.rejected(409, lambda: call(route, 'DELETE', {'revision': 1}, a))
        deleted = call(route, 'DELETE', {'revision': winner['revision']}, a)
        self.assertTrue(deleted['deleted'])
        self.assertEqual('', deleted['title'])
        self.assertEqual(deleted, call(route, 'DELETE', {'revision': winner['revision']}, a))
        self.rejected(410, lambda: call(route, 'PUT', fields, a))
        self.assertNotIn(event, [row['id'] for row in call(records + '?filter=deleted%3Dfalse', token=b)['items']])

    def test_period_history_estimate_is_always_on_robust_and_private(self):
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        users = [dict(email=f'calendar-{secrets.token_hex(5)}@example.test', name=key,
                      password=secrets.token_hex(12)) for key in ('A', 'B')]
        space = call('collections/spaces/records', 'POST', {}, admin)['id']
        tokens = []
        for user in users:
            call('collections/members/records', 'POST',
                 dict(email=user['email'], displayName=user['name'], password=user['password'],
                      passwordConfirm=user['password'], space=space), admin)
            tokens.append(login(user['email'], user['password'])['token'])
        a, b = tokens
        call('couple/period-preferences', 'PUT', dict(gender='female'), a)
        period = 'couple/period'
        route = period + '/calendar'
        today = datetime.now(timezone(timedelta(hours=8))).date()
        day = lambda ago: (today - timedelta(days=ago)).isoformat()
        call(period, 'PUT', dict(start=day(155), cycle=28, duration=5, reminder=True, ongoing=False), a)
        for ago in (125, 94):
            call(period + '/entry/' + secrets.token_hex(8)[:15], 'PUT', dict(start=day(ago), end='', endUnknown=True), a)
        early = call(period, token=a)
        self.assertTrue(early['profile']['useHistory'])
        self.assertNotIn('estimate', early)
        self.assertEqual(call(route, token=a)['own']['expected'], dict(start=day(63), end=day(63)))
        self.assertEqual(day(63), early['next'])  # median(30, 31) rounds up to 31
        for ago in (35, 5):
            result = call(period + '/entry/' + secrets.token_hex(8)[:15], 'PUT', dict(start=day(ago), end='', endUnknown=True), a)
        self.assertEqual(day(-25), result['next'])  # 59-day gap is not a second recorded cycle
        self.assertEqual(3, result['estimate']['samples'])
        self.assertLess(result['estimate']['from'], result['next'])
        self.assertGreater(result['estimate']['through'], result['next'])
        self.assertEqual(result['next'], call(route, token=a)['own']['expected']['start'])
        call(period + '/sharing', 'PUT', dict(sharing=True, autoStart=False, autoEnd=False), a)
        partner = call(period + '/activity', token=b)['partner']
        self.assertNotIn('estimate', partner)
        self.assertEqual(result['next'], partner['next'])
        fixed = call(period + '/settings', 'PUT', dict(useHistory=False), a)
        self.assertEqual(result['next'], fixed['next'])
        self.assertTrue(fixed['profile']['useHistory'])
        self.assertEqual(result['estimate'], fixed['estimate'])

    def test_period_date_calendar_requires_both_grants_and_covers_history(self):
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        users = [dict(email=f'calendar-{secrets.token_hex(5)}@example.test', name=key,
                      password=secrets.token_hex(12)) for key in ('A', 'B')]
        space = call('collections/spaces/records', 'POST', {}, admin)['id']
        tokens = []
        for user in users:
            call('collections/members/records', 'POST',
                 dict(email=user['email'], displayName=user['name'], password=user['password'],
                      passwordConfirm=user['password'], space=space), admin)
            tokens.append(login(user['email'], user['password'])['token'])
        a, b = tokens
        call('couple/period-preferences', 'PUT', dict(gender='female'), a)
        period = 'couple/period'
        route = period + '/calendar'
        today = datetime.now(timezone(timedelta(hours=8))).date()
        first = today - timedelta(days=45)
        last = today - timedelta(days=14)
        call(period, 'PUT', dict(start=str(first), end=str(first + timedelta(days=4)),
                                 ongoing=False, cycle=28, duration=5, reminder=False), a)
        call(period + '/entry/' + secrets.token_hex(8)[:15], 'PUT', dict(start=str(last), end='', endUnknown=True), a)
        self.assertIsNone(call(route, token=b)['partner'])
        self.rejected(401, lambda: call(route))
        self.assertTrue(call(route, 'PUT', {'sharing': True}, a)['sharing'])
        self.assertIsNone(call(period + '/activity', token=b)['partner'])
        self.assertIsNone(call(route, token=b)['partner'])
        def share(on):
            call(period + '/sharing', 'PUT', dict(sharing=on, autoStart=False, autoEnd=False), a)
        share(True)
        expected = {'actual': [{'start': str(last), 'end': str(last)},
                               {'start': str(first), 'end': str(first + timedelta(days=4))}],
                    'expected': {'start': str(last + timedelta(days=31)), 'end': str(last + timedelta(days=35))}}
        self.assertEqual(expected, call(route, token=b)['partner'])
        self.assertEqual(expected, call(route, token=a)['own'])
        self.assertFalse(call(route, 'PUT', {'sharing': False}, a)['sharing'])
        self.assertIsNone(call(route, token=b)['partner'])
        self.assertEqual(expected, call(route, token=a)['own'])
        call(route, 'PUT', {'sharing': True}, a)
        self.assertEqual(expected, call(route, token=b)['partner'])
        yesterday = str(today - timedelta(days=1))
        call(period + '/entry/' + secrets.token_hex(8)[:15], 'PUT', dict(start=yesterday, end='', endUnknown=False), a)
        self.assertEqual({'start': str(today), 'end': str(today)}, call(route, token=b)['partner']['pending'])
        share(False)
        self.assertIsNone(call(route, token=b)['partner'])
        share(True)
        self.assertIsNone(call(route, token=b)['partner'])
        call(route, 'PUT', {'sharing': True}, a)
        call(period + '/settings', 'PUT', {'disabled': True}, a)
        call(period + '/settings', 'PUT', {'disabled': False}, a)
        self.assertIsNone(call(route, token=b)['partner'])

    def test_p2_period_calendar_is_private_and_uses_calendar_days(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/period'
        today = datetime.now(timezone(timedelta(hours=8))).date()
        last = today - timedelta(days=5)
        start = last.isoformat()
        expected = (last + timedelta(days=28)).isoformat()
        initial = call(route, 'PUT', dict(start=start, cycle=28, duration=4, reminder=False, ongoing=False), a)
        self.assertEqual(expected, initial['next'])
        self.assertEqual(start, initial['entries'][0]['start'])
        self.assertEqual('', initial['entries'][0]['end'])
        self.assertTrue(initial['entries'][0]['endUnknown'])
        self.assertFalse(initial['active'])
        self.assertEqual([], call(route, token=b)['entries'])
        self.rejected(403, lambda: call(route, token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))
        self.rejected(401, lambda: call(route))
        entry = initial['entries'][0]['id']
        self.rejected(403, lambda: call(f'{route}/entry/{entry}', 'DELETE', token=b))
        self.rejected(400, lambda: call(f'{route}/entry/{entry}', 'PUT', dict(start='2026-02-30', end=''), a))
        later = today.isoformat()
        updated = call(f'{route}/entry/{entry}', 'PUT', dict(start=later, end=later), a)
        self.assertEqual((today + timedelta(days=28)).isoformat(), updated['next'])
        day = call(f'{route}/day/{later}', 'PUT', dict(flow='少', pain='轻', mood='平静'), a)
        self.assertEqual('平静', day['notes'][0]['mood'])
        edited = call(f'{route}/day/{later}', 'PUT', dict(field='flow', value='多'), a)['notes'][0]
        self.assertEqual(('多', '轻', '平静'), (edited['flow'], edited['pain'], edited['mood']))
        self.assertEqual([], call(route, token=b)['notes'])
        call(f'{route}/day/{later}', 'DELETE', token=a)
        self.assertEqual([], call(f'{route}/entry/{entry}', 'DELETE', token=a)['entries'])
        started = f'{route}/entry/{secrets.token_hex(8)[:15]}'
        begin = dict(start=later, end='', confirm='start')
        self.assertTrue(call(started, 'PUT', begin, a)['active'])
        self.assertEqual(1, len(call(started, 'PUT', begin, a)['entries']))
        self.rejected(400, lambda: call(f'{route}/entry/{secrets.token_hex(8)[:15]}', 'PUT', begin, a))
        finish = dict(start=later, end=later, confirm='end')
        self.assertFalse(call(started, 'PUT', finish, a)['active'])
        self.assertFalse(call(started, 'PUT', finish, a)['active'])
        call(started, 'DELETE', token=a)

    def test_p2_period_sharing_revokes_cards_and_requires_owner_to_accept_drafts(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/period'
        today = datetime.now(timezone(timedelta(hours=8))).date()
        start = (today - timedelta(days=14)).isoformat()
        call(route, 'PUT', dict(start=start, cycle=28, duration=5, reminder=False), a)
        record = next((item for item in call(route, token=a)['entries'] if item['start'] == start), None)
        if record is None:
            entry_id = secrets.token_hex(8)[:15]
            record = call(f'{route}/entry/{entry_id}', 'PUT', dict(start=start, end=''), a)['entries'][0]
        config = dict(sharing=True, autoStart=True, autoEnd=False)
        call(f'{route}/sharing', 'PUT', config, a)
        self.assertEqual({'next', 'active'}, set(call(route, token=b)['partner']))
        letter = f'{route}/card/{secrets.token_hex(8)[:15]}'
        self.assertTrue(call(route, token=b)['careLetter'])
        self.rejected(400, lambda: call(letter, 'POST', dict(kind='care', partner=True, text=' '), b))
        self.rejected(400, lambda: call(letter, 'POST', dict(kind='care', partner=True, text='x'*401), b))
        call(letter, 'POST', dict(kind='care', partner=True, text='  抱抱  '), b)
        self.assertEqual('shared', call(letter, token=a)['state'])
        self.assertEqual({'text': '抱抱'}, call(letter, token=a)['payload'])
        card_id = secrets.token_hex(8)[:15]
        card = f'{route}/card/{card_id}'
        call(card, 'POST', dict(kind='record', entry=record['id']), a)
        self.assertEqual(start, call(card, token=b)['payload']['start'])
        self.assertTrue(call(route, token=a)['recordFieldSelection'])
        note = dict(flow='中', pain='轻', mood='仅自己可见')
        call(f'{route}/day/{start}', 'PUT', note, a)
        selected_card = f'{route}/card/{secrets.token_hex(8)[:15]}'
        self.rejected(400, lambda: call(selected_card, 'POST', dict(kind='record', day=start, fields=['owner']), a))
        self.rejected(400, lambda: call(selected_card, 'POST', dict(kind='record', day=start, fields=[]), a))
        call(selected_card, 'POST', dict(kind='record', day=start, fields=['flow']), a)
        self.assertEqual(dict(day=start, flow='中'), call(selected_card, token=b)['payload'])
        legacy_card = f'{route}/card/{secrets.token_hex(8)[:15]}'
        call(legacy_card, 'POST', dict(kind='record', day=start), a)
        self.assertEqual(note | dict(day=start), call(legacy_card, token=b)['payload'])
        request = f'{route}/card/{secrets.token_hex(8)[:15]}'
        self.rejected(400, lambda: call(request, 'POST', dict(kind='request', text='   '), a))
        call(request, 'POST', dict(kind='request', text='  帮我拿个热水袋  '), a)
        self.assertEqual(dict(text='帮我拿个热水袋'), call(request, token=b)['payload'])
        self.assertEqual('rejected', call(request, 'PUT', dict(accept=False), b)['state'])
        draft_id = secrets.token_hex(8)[:15]
        draft = f'{route}/card/{draft_id}'
        call(draft, 'POST', dict(kind='proposal', partner=True, start=today.isoformat(), end=''), b)
        self.assertFalse(any(row['id'] == draft_id for row in call(route, token=a)['entries']))
        self.rejected(403, lambda: call(draft, 'PUT', dict(accept=True), b))
        self.assertEqual('accepted', call(draft, 'PUT', dict(accept=True), a)['state'])
        self.assertEqual('accepted', call(draft, 'PUT', dict(accept=False), a)['state'])
        self.assertEqual(1, sum(row['id'] == draft_id for row in call(route, token=a)['entries']))
        call(f'{route}/sharing', 'PUT', config | {'sharing': False}, a)
        self.assertIsNone(call(route, token=b)['partner'])
        self.assertEqual({'state': 'revoked'}, call(card, token=b))
        self.assertEqual({'state': 'revoked'}, call(selected_card, token=b))
        self.assertEqual({'state': 'revoked'}, call(letter, token=a))
        self.rejected(403, lambda: call(f'{route}/card/{secrets.token_hex(8)[:15]}', 'POST', dict(kind='care', partner=True, text='抱抱'), b))
        call(f'{route}/sharing', 'PUT', config, a)
        self.assertEqual({'state': 'revoked'}, call(card, token=b))

    def test_period_assistant_pair_permissions_and_lifecycle(self):
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        users = [dict(email=f'period-{secrets.token_hex(6)}@example.test', name=key,
                      password=secrets.token_hex(12)) for key in 'AB']
        space = call('collections/spaces/records', 'POST', {}, admin)['id']
        sessions = []
        for user in users:
            call('collections/members/records', 'POST',
                 dict(email=user['email'], displayName=user['name'], password=user['password'],
                      passwordConfirm=user['password'], space=space), admin)
            sessions.append(login(user['email'], user['password']))
        a, b = (session['token'] for session in sessions)
        owner = sessions[0]['record']['id']
        partner = sessions[1]['record']['id']
        route = 'couple/period'
        today = datetime.now(timezone(timedelta(hours=8))).date()
        day = today.isoformat()
        before = (today - timedelta(days=35)).isoformat()
        ended = (today - timedelta(days=31)).isoformat()

        def new_route(resource):
            return f'{route}/{resource}/{secrets.token_hex(8)[:15]}'

        invitation = new_route('card')
        call('couple/period-preferences', 'PUT', dict(gender='female'), a)
        call('couple/period-preferences', 'PUT', dict(gender='male'), b)
        with self.subTest('male cannot enable'):
            self.rejected(403, lambda: call(route, 'PUT', dict(start=day, cycle=28, duration=5, ongoing=True, reminder=False), b))
        with self.subTest('cannot invite male'):
            self.rejected(403, lambda: call(new_route('card'), 'POST', dict(kind='invite'), a))
        call(invitation, 'POST', dict(kind='invite'), b)
        self.assertFalse(call(invitation, token=b)['actionable'])
        self.rejected(403, lambda: call(new_route('card'), 'POST', dict(kind='setup'), b))
        self.assertFalse(call(route + '/activity', token=a)['canInvite'])
        self.assertTrue(call(route + '/activity', token=b)['canInvite'])
        received = call(invitation, token=a)
        self.assertEqual('invite', received['kind'])
        self.assertTrue(received['actionable'])
        self.assertIsNone(call(route, token=b)['partner'])
        self.rejected(403, lambda: call(invitation, token=outsider))

        setup = new_route('card')
        call(setup, 'POST', dict(kind='setup'), a)
        self.assertTrue(call(setup, token=b)['actionable'])
        draft = dict(start=before, end='', cycle=28, duration=5, ongoing=False)
        self.rejected(403, lambda: call(setup, 'PUT', draft | dict(action='submit'), a))
        self.assertEqual('submitted', call(setup, 'PUT', draft | dict(action='submit'), b)['state'])
        self.assertIsNone(call(route, token=a)['profile'])
        self.rejected(403, lambda: call(setup, 'PUT', draft | dict(accept=True), b))
        confirmed = draft | dict(end=ended, accept=True)
        self.assertEqual('accepted', call(setup, 'PUT', confirmed, a)['state'])
        self.assertEqual('accepted', call(setup, 'PUT', confirmed, a)['state'])
        snapshot = call(route, token=a)
        self.assertFalse(call(invitation, token=a)['actionable'])
        self.assertEqual((today - timedelta(days=7)).isoformat(), snapshot['next'])
        initial = snapshot['entries'][0]
        self.assertEqual(ended, initial['end'])
        self.assertIs(snapshot['profile']['showOvulation'], True)
        settings = f'{route}/settings'
        self.rejected(400, lambda: call(settings, 'PUT', dict(showOvulation='true'), a))
        self.assertIs(call(settings, 'PUT', dict(showOvulation=True), a)['profile']['showOvulation'], True)
        self.rejected(403, lambda: call(settings, 'PUT', dict(showOvulation=True), b))
        self.rejected(400, lambda: call(new_route('entry'), 'PUT', dict(start=before, end=ended), a))
        self.rejected(400, lambda: call(route, 'PUT', dict(cycle=16, duration=5, reminder=False), a))
        self.assertEqual([], call(route, token=b)['intimacy'])

        daily_path = f'{route}/day/{day}'
        detail = dict(id=secrets.token_hex(8)[:15], count=3, measure='pill')
        self.rejected(400, lambda: call(daily_path, 'PUT', dict(patch=dict(spotting='invalid'), intimacy=detail), a))
        self.assertFalse(call(route, token=a)['intimacy'])
        payload = dict(patch=dict(spotting='少量'), intimacy=detail)
        for _ in range(2):
            combined = call(daily_path, 'PUT', payload, a)
            self.assertEqual('少量', combined['notes'][0]['spotting'])
            self.assertEqual([detail | dict(day=day, hour=None)], combined['intimacy'])
        self.assertEqual([], call(route, token=b)['intimacy'])
        call(daily_path, 'DELETE', token=a)
        call(route + '/intimacy/' + detail['id'], 'DELETE', token=a)

        intimacy = new_route('intimacy')
        record = dict(day=day, hour=0, count=2, measure='condom')
        created = call(intimacy, 'PUT', record, a)['intimacy'][0]
        self.assertEqual(record | dict(id=created['id']), created)
        self.rejected(403, lambda: call(intimacy, 'DELETE', token=b))
        optional = new_route('intimacy')
        optional_id = optional.rsplit('/', 1)[-1]
        minimal = dict(day=day, count=1)
        for fields in ({}, dict(hour=0), dict(measure='none'), dict(hour=None, measure=None)):
            result = call(optional, 'PUT', minimal | fields, a)
            item = next(item for item in result['intimacy'] if item['id'] == optional_id)
            self.assertEqual(dict(id=optional_id, hour=None, measure=None) | minimal | fields, item)
        self.assertEqual(created, call(route, token=a)['intimacy'][0])
        for fields in (dict(hour=24), dict(hour='0'), dict(measure='invalid')):
            self.rejected(400, lambda: call(optional, 'PUT', minimal | fields, a))
        self.rejected(403, lambda: call(optional, 'PUT', minimal, b))
        intimate_card = new_route('card')
        self.rejected(403, lambda: call(intimate_card, 'POST', dict(kind='intimacy', record=created['id']), a))
        sharing = dict(sharing=True, autoStart=False, autoEnd=False)
        call(f'{route}/sharing', 'PUT', sharing, a)
        optional_card = new_route('card')
        call(optional_card, 'POST', dict(kind='intimacy', record=optional_id), a)
        self.assertEqual({'day': day}, call(optional_card, token=b)['payload'])
        call(optional, 'DELETE', token=a)
        call(intimate_card, 'POST', dict(kind='intimacy', record=created['id']), a)
        self.assertEqual({'day': day}, call(intimate_card, token=b)['payload'])
        activity = call(f'{route}/activity', token=b)
        self.assertTrue({'profile', 'intimacy', 'entries', 'notes'}.isdisjoint(activity))
        self.assertNotIn('showOvulation', activity['partner'])
        self.assertIs(call(settings, 'PUT', dict(showOvulation=False), a)['profile']['showOvulation'], True)

        daily = f'{route}/day/{day}'
        self.rejected(400, lambda: call(daily, 'PUT', dict(field='spotting', value='invalid'), a))
        for field, value in [('spotting', '有'), ('pain', '比较痛'), ('mood', '一般')]:
            updated = call(daily, 'PUT', dict(field=field, value=value, canonical=True), a)
        self.assertEqual(snapshot['next'], updated['next'])
        self.assertEqual([initial], updated['entries'])
        self.assertEqual(dict(day=day, flow='', pain='比较痛', mood='一般', spotting='有'), updated['notes'][0])
        self.assertTrue(updated['dayPatch'])
        saved = call(daily, 'PUT', dict(patch=dict(flow='中量', pain='轻微痛', mood='开心')), a)
        self.assertEqual(dict(day=day, flow='中量', pain='轻微痛', mood='开心', spotting='有'), saved['notes'][0])
        for invalid in [dict(flow='大量', pain='invalid'), dict(owner=partner), {}, [], None]:
            self.rejected(400, lambda: call(daily, 'PUT', dict(patch=invalid), a))
        self.assertEqual(saved['notes'], call(route, token=a)['notes'])
        self.assertEqual([], call(route, token=b)['notes'])
        legacy = new_route('card')
        call(legacy, 'POST', dict(kind='record', day=day), a)
        self.assertNotIn('spotting', call(legacy, token=b)['payload'])
        explicit = new_route('card')
        call(explicit, 'POST', dict(kind='record', day=day, fields=['spotting']), a)
        self.assertEqual(dict(day=day, spotting='有'), call(explicit, token=b)['payload'])
        updated = call(daily, 'PUT', dict(flow='', pain='', mood=''), a)
        self.assertEqual('有', updated['notes'][0]['spotting'])
        self.assertEqual([], call(daily, 'PUT', dict(field='spotting', value='', canonical=True), a)['notes'])

        quiz = new_route('card')
        call(quiz, 'POST', dict(kind='quiz'), a)
        self.assertTrue(call(quiz, token=b)['actionable'])
        self.assertNotIn('answers', call(quiz, token=b)['payload'])
        self.assertEqual(quiz.split('/')[-1], call(f'{route}/activity', token=b)['inbox'][0]['id'])
        self.rejected(403, lambda: call(quiz, 'PUT', dict(step=0, answer=before), a))
        self.rejected(400, lambda: call(quiz, 'PUT', dict(step=2, answer='5'), b))
        self.assertEqual([True], call(quiz, 'PUT', dict(step=0, answer=before), b)['payload']['checks'])
        self.assertEqual([True], call(quiz, 'PUT', dict(step=0, answer=day), b)['payload']['checks'])
        call(quiz, 'PUT', dict(step=1, answer='27'), b)
        result = call(quiz, 'PUT', dict(step=2, answer='5'), b)
        self.assertEqual('accepted', result['state'])
        self.assertEqual((2, 1), (result['payload']['correct'], result['payload']['wrong']))
        quiz_id = quiz.rsplit('/', 1)[-1]
        quiz_receipts = f'collections/messages/records?filter=reply%3D%22{quiz_id}%22'
        results = call(quiz_receipts, token=a)['items']
        self.assertEqual(1, len(results), 'The quiz participant sends one result after the last answer')
        self.assertEqual(partner, results[0]['owner'])
        quiz_receipt_path = f'{route}/card/{results[0]["id"]}'
        quiz_receipt = call(quiz_receipt_path, token=a)
        self.assertEqual(dict(quizResult=True, correct=2, wrong=1), quiz_receipt['payload'])
        self.assertNotIn('checks', call(quiz, token=a)['payload'])
        call(quiz, 'PUT', dict(step=2, answer='3'), b)
        self.assertEqual([results[0]['id']], [item['id'] for item in call(quiz_receipts, token=a)['items']])
        self.assertEqual([], call(f'{route}/activity', token=b)['inbox'])
        stale = new_route('card')
        call(stale, 'POST', dict(kind='quiz'), a)
        call(route, 'PUT', dict(cycle=30, duration=5, reminder=False), a)
        self.assertEqual({'state': 'revoked'}, call(stale, token=b))
        self.assertEqual([], call(f'{route}/activity', token=b)['inbox'])
        for cycle, duration in [(17, 3), (60, 15)]:
            configured = call(route, 'PUT', dict(cycle=cycle, duration=duration, reminder=False), a)
            self.assertEqual((cycle, duration), (configured['profile']['cycle'], configured['profile']['duration']))
            self.assertEqual((today - timedelta(days=35 - cycle)).isoformat(), configured['next'])
            self.assertEqual(ended, configured['entries'][0]['end'])
        for cycle, duration in [(61, 5), (28, 2), (28, 16)]:
            self.rejected(400, lambda: call(route, 'PUT', dict(cycle=cycle, duration=duration, reminder=False), a))
        call(route, 'PUT', dict(cycle=30, duration=5, reminder=False), a)

        pain = new_route('card')
        call(pain, 'POST', dict(kind='painProposal', day=day, value='比较痛'), b)
        self.assertEqual([], call(route, token=a)['notes'])
        self.assertEqual('accepted', call(pain, 'PUT', dict(accept=True), a)['state'])
        self.assertEqual('比较痛', call(route, token=a)['notes'][0]['pain'])

        start_route = new_route('entry')
        call(start_route, 'PUT', dict(start=day, end='', confirm='start'), a)
        self.rejected(403, lambda: call(new_route('card'), 'POST', dict(kind='selfReport', value='超级棒'), b))
        call(settings, 'PUT', dict(allowPerformance=True), a)
        self.assertTrue(call(f'{route}/activity', token=b)['partner']['canSelfReport'])
        manual = new_route('card')
        self.assertEqual('shared', call(manual, 'POST', dict(kind='selfReport', value='超级棒'), b)['state'])
        self.assertNotIn('performance', call(route, token=a)['notes'][0])
        profile = next(item for item in call('collections/period_profiles/records', token=admin)['items'] if item['owner'] == owner)
        if datetime.now(timezone(timedelta(hours=8))).hour < 16:
            self.assertFalse(call(f'{route}/prompt', 'POST', dict(partner=True), b)['claimed'])
            call(f'collections/period_profiles/records/{profile["id"]}', 'PATCH', dict(partnerPromptDay=day), admin)
        else:
            self.assertTrue(call(f'{route}/prompt', 'POST', dict(partner=True), b)['claimed'])
            self.assertFalse(call(f'{route}/prompt', 'POST', dict(partner=True), b)['claimed'])
        rating = new_route('card')
        call(rating, 'POST', dict(kind='performance', value='超级棒'), b)
        self.rejected(403, lambda: call(rating, 'PUT', dict(accept=True), b))
        self.assertNotIn('performance', call(route, token=a)['notes'][0])
        call(rating, 'PUT', dict(accept=True, value='还不错'), a)
        self.assertEqual('还不错', call(route, token=a)['notes'][0]['performance'])
        rating_id = rating.rsplit('/', 1)[-1]
        receipt_filter = f'collections/messages/records?filter=reply%3D%22{rating_id}%22'
        receipts = call(receipt_filter, token=b)['items']
        self.assertEqual(1, len(receipts), 'The record owner must send one distinct confirmation receipt')
        receipt = receipts[0]
        self.assertEqual(owner, receipt['owner'])
        receipt_path = f'{route}/card/{receipt["id"]}'
        self.assertEqual(dict(day=day, performance='还不错', performanceReceipt=True), call(receipt_path, token=b)['payload'])
        self.assertEqual('超级棒', call(rating, token=b)['payload']['selfRating'])
        call(rating, 'PUT', dict(accept=True, value='很糟糕'), a)
        self.assertEqual([receipt['id']], [item['id'] for item in call(receipt_filter, token=b)['items']])
        self.assertEqual('还不错', call(rating, token=b)['payload']['performance'])

        feedback = call('collections/period_feedback/records', 'POST',
                        dict(owner=owner, category='bug', body='日历反馈'), a,
                        files=[('image', 'sample.png', 'image/png', PHOTO)])
        self.rejected(404, lambda: call(f'collections/period_feedback/records/{feedback["id"]}', token=b))
        self.rejected(400, lambda: call('collections/period_feedback/records', 'POST',
                                       dict(owner=partner, category='bug', body='冒充伴侣'), a))

        call(f'{route}/day/{day}', 'PUT', dict(field='performance', value=''), a)
        call(f'collections/period_profiles/records/{profile["id"]}', 'PATCH', dict(partnerPromptDay=day, performanceDay=''), admin)
        late_rating = new_route('card')
        call(start_route, 'DELETE', token=a)
        self.rejected(403, lambda: call(late_rating, 'POST', dict(kind='performance', value='超级棒'), b))
        call(start_route, 'PUT', dict(start=day, end='', confirm='start'), a)
        call(late_rating, 'POST', dict(kind='performance', value='超级棒'), b)
        call(start_route, 'DELETE', token=a)
        self.assertEqual([], call(f'{route}/activity', token=a)['inbox'])
        self.assertEqual({'state': 'revoked'}, call(late_rating, 'PUT', dict(accept=True), a))
        self.assertNotIn('performance', call(route, token=a)['notes'][0])
        call(start_route, 'PUT', dict(start=day, end='', confirm='start'), a)
        call(start_route, 'PUT', dict(start=day, end=day, confirm='end'), a)
        partner_summary = call(f'{route}/activity', token=b)['partner']
        self.assertFalse(partner_summary['active'])
        self.assertTrue(partner_summary['endedToday'])
        disabled = call(settings, 'PUT', dict(disabled=True), a)
        self.assertTrue(disabled['profile']['disabled'])
        self.assertEqual(2, len(disabled['entries']))
        self.assertEqual('', disabled['next'])
        self.assertIsNone(call(route, token=b)['partner'])
        self.assertEqual({'state': 'revoked'}, call(intimate_card, token=b))
        self.assertEqual({'state': 'revoked'}, call(receipt_path, token=b))
        self.assertEqual({'state': 'revoked'}, call(quiz_receipt_path, token=b))
        reopened = call(settings, 'PUT', dict(disabled=False), a)
        self.assertFalse(reopened['profile']['sharing'])
        self.assertEqual(initial, reopened['entries'][-1])
        self.assertEqual(created, reopened['intimacy'][0])
        call(start_route, 'DELETE', token=a)
        empty = call(f'{route}/entry/{initial["id"]}', 'DELETE', token=a)
        self.assertEqual('', empty['next'])
        self.assertEqual(30, empty['profile']['cycle'])

    def test_p2_usage_revocation_hides_history_and_rejects_old_uploads(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/usage'
        config = dict(apps=[dict(package='app.example.allowed', label='Allowed')], opens=True, duration=True)
        own = call(route, 'PUT', config, a)['own']
        start = int(time.time() * 1000)
        event = dict(package='app.example.allowed', kind='open', start=start, end=start)
        ignored = [event | {'package': 'app.example.private'}, event | {'start': start - 604_800_000}]
        upload = dict(version=own['version'], events=[event, event, *ignored])
        call(f'{route}/events', 'POST', upload, a)
        self.assertEqual(['Allowed'], [row['label'] for row in call(route, token=b)['partner']['events']])
        call(route, 'PUT', config | {'opens': False}, a)
        self.assertEqual([], call(route, token=b)['partner']['events'])
        new = call(route, 'PUT', config, a)['own']
        self.rejected(409, lambda: call(f'{route}/events', 'POST', upload, a))
        call(f'{route}/events', 'POST', upload | {'version': new['version']}, a)
        self.assertEqual([], call(route, token=b)['partner']['events'])
        call(route, 'PUT', config | {'apps': []}, a)
        self.assertIsNone(call(route, token=b)['partner'])
        self.rejected(403, lambda: call(route, token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))
        self.assertLess(abs(call(f'{route}/preview', token=b)['serverTime'] - int(time.time() * 1000)), 5000)
        revoke_key = secrets.token_hex(32)
        call(route, 'PUT', config | {'revokeKey': revoke_key}, a)
        call(f'{route}/revoke', 'POST', {'key': secrets.token_hex(32)})
        self.assertIsNotNone(call(route, token=b)['partner'])
        call(f'{route}/revoke', 'POST', {'key': revoke_key})
        self.assertIsNone(call(route, token=b)['partner'])

    def test_p2_usage_shares_activity_for_large_app_lists(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/usage'
        apps = [dict(package=f'app.example.usage{i:03}', label=f'Application {i:03} ' + 'a' * 60) for i in range(200)]
        config = dict(apps=apps, opens=True, duration=True)
        legacy = call(route, 'PUT', config | {'apps': apps[:10]}, a)['own']['apps'][0]
        own = call(route, 'PUT', config, a)['own']
        self.assertEqual(len(apps), len(own['apps']))
        self.assertEqual(legacy, own['apps'][0])
        last = own['apps'][-1]
        self.assertEqual(apps[-1]['package'], last['package'])
        start = max(last['openSince'], last['durationSince'])
        events = [dict(package=last['package'], kind=kind, start=start, end=end)
                  for kind, end in [('open', start), ('duration', start + 500)]]
        call(f'{route}/events', 'POST', dict(version=own['version'], events=events), a)
        partner = call(route, token=b)['partner']['events']
        self.assertCountEqual([(last['label'], 'open'), (last['label'], 'duration')],
                              [(row['label'], row['kind']) for row in partner])

    def test_p2_album_video_follows_existing_media_permissions(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        outsider = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        route = 'collections/album/records'
        record_id = secrets.token_hex(8)[:15]
        data = dict(id=record_id, space=first['record']['space'], owner=first['record']['id'])
        saved = call(route, 'POST', data, a, [('photo', 'video.mp4', 'video/mp4', VIDEO_HEADER)])
        try:
            read = call(f'{route}/{record_id}', token=b)
            self.assertEqual(saved['photo'], read['photo'])
            token = call('files/token', 'POST', {}, b)['token']
            media = f"files/album/{record_id}/{read['photo']}?token={token}"
            self.assertEqual(VIDEO_HEADER, call(media, raw=True))
            self.rejected(404, lambda: call(f'{route}/{record_id}', token=outsider))
            self.rejected(404, lambda: call(f'{route}/{record_id}', 'DELETE', token=b))
        finally:
            call(f'{route}/{record_id}', 'DELETE', token=a)

    def test_p2_question_exchange_custom_prompt_is_shared_and_locked(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/questions'
        item = f'{route}/{secrets.token_hex(8)[:15]}'
        for invalid in ({'customQuestion': '  '}, {'customQuestion': 123},
                        {'customQuestion': '题' * 201}, {'question': 1, 'customQuestion': '有效题目'}):
            self.rejected(400, lambda: call(item, 'POST', invalid, a))
        self.assertIsNone(call(route, token=b)['active'])

        original = '周末想做什么？'
        self.assertEqual(original, call(item, 'POST', {'customQuestion': f'  {original}  '}, a)['active']['question'])
        self.assertEqual(original, call(route, token=b)['active']['question'])
        self.rejected(403, lambda: call(item, 'PATCH', {'customQuestion': '伴侣替换题目'}, b))
        question = '新的问题' + '🌻' * 196
        self.assertEqual(question, call(item, 'PATCH', {'customQuestion': question}, a)['active']['question'])
        self.rejected(409, lambda: call(item, 'PUT', {'question': original, 'answer': '过期答案'}, b))

        call(item, 'PUT', {'question': question, 'answer': '一起散步'}, b)
        self.assertNotIn('partnerAnswer', call(route, token=a)['active'])
        self.rejected(409, lambda: call(item, 'PATCH', {'customQuestion': '锁定后换题'}, a))
        shared = call(item, 'PUT', {'question': question, 'answer': '去公园'}, a)['history'][0]
        self.assertEqual(question, shared['question'])
        self.assertEqual('一起散步', shared['partnerAnswer'])
        self.assertEqual(question, call(f'{route}/export', token=b)['items'][0]['question'])
        call(item, 'DELETE', token=a)
        call(item, 'DELETE', token=b)

    def test_p2_question_exchange_has_one_round_and_unlocks_only_after_both_answers(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'couple/questions'
        question = call(route, token=a)['questions'][0]['id']
        ids = [secrets.token_hex(8)[:15] for _ in range(2)]
        with ThreadPoolExecutor() as executor:
            futures = [executor.submit(call, f'{route}/{id}', 'POST', {'question': question}, member)
                       for id, member in zip(ids, (a, b))]
            results = []
            for future in futures:
                try:
                    results.append(future.result())
                except HTTPError as rejected:
                    with rejected:
                        self.assertEqual(409, rejected.code)
        self.assertEqual(1, len(results))
        current = results[0]['active']
        sender, partner = (a, b) if current['id'] == ids[0] else (b, a)
        item = f"{route}/{current['id']}"
        call(item, 'PUT', {'answer': 'private first answer', 'question': current['question']}, sender)
        self.assertNotIn('partnerAnswer', call(route, token=partner)['active'])
        self.assertEqual([], call(f'{route}/export', token=partner)['items'])
        self.rejected(409, lambda: call(item, 'PATCH', {'question': question}, sender))
        call(item, 'PUT', {'answer': 'other answer', 'question': current['question']}, partner)
        self.assertEqual('private first answer', call(route, token=partner)['history'][0]['partnerAnswer'])
        call(item, 'DELETE', token=sender)
        self.assertEqual([], call(route, token=partner)['history'])
        self.assertEqual('other answer', call(route, token=partner)['private'][0]['answer'])
        self.assertEqual([], call(f'{route}/export', token=partner)['items'])
        self.rejected(401, lambda: call(route))
        self.rejected(403, lambda: call(item, 'DELETE', token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))

    def test_p2_steps_distinguishes_zero_unavailable_and_revoked(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        today = datetime.now(timezone(timedelta(hours=8))).date().isoformat()
        route = 'couple/steps'
        scope = call(route, 'PUT', dict(goal=8000, sharing=True), a)['own']
        self.assertIsNone(call(route, token=b)['partner']['count'])
        call(f'{route}/day', 'PUT', dict(day=today, count=0, version=scope['version']), a)
        self.assertEqual(0, call(route, token=b)['partner']['count'])
        call(route, 'PUT', dict(goal=8000, sharing=False), a)
        self.assertIsNone(call(route, token=b)['partner'])
        self.rejected(409, lambda: call(f'{route}/day', 'PUT', dict(day=today, count=8, version=scope['version']), a))
        key = secrets.token_hex(32)
        call(route, 'PUT', dict(goal=8000, sharing=True, revokeKey=key), a)
        call(f'{route}/revoke', 'POST', {'key': key})
        self.assertIsNone(call(route, token=b)['partner'])

    def test_album_derivatives_keep_aspect_ratio_and_never_replace_original(self):
        def chunk(tag, payload):
            return struct.pack('>I', len(payload)) + tag + payload + struct.pack('>I', zlib.crc32(tag + payload))

        header = struct.pack('>IIBBBBB', 1600, 800, 8, 2, 0, 0, 0)
        pixels = zlib.compress((bytes([0]) + bytes([30, 60, 90]) * 1600) * 800)
        image = PHOTO[:8] + chunk(b'IHDR', header) + chunk(b'IDAT', pixels) + chunk(b'IEND', b'')
        member, partner = self.members()
        path = 'collections/album/records'
        row = call(path, 'POST', dict(space=member['record']['space'], owner=member['record']['id']),
                   member['token'], [('photo', 'sample.png', 'image/png', image)])
        try:
            token = call('files/token', 'POST', {}, partner['token'])['token']
            url = f"files/album/{row['id']}/{row['photo']}?token={token}"
            for width in (480, 1280):
                thumb = call(f'{url}&thumb={width}x{width}f', raw=True)
                self.assertEqual((width, width // 2), struct.unpack('>II', thumb[16:24]))
            self.assertEqual(image, call(url, raw=True))
        finally:
            call(path + '/' + row['id'], 'DELETE', token=member['token'])

    def test_map_pins_share_with_pair_and_keep_album_independent(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        other = os.environ['COUPLE_TEST_OUTSIDER_TOKEN']
        route = 'collections/map_pins/records'
        space = first['record']['space']
        album = 'collections/album/records'
        photo = call(album, 'POST', dict(space=space, owner=first['record']['id']), a,
                     [('photo', 'garden.png', 'image/png', PHOTO)])
        body = dict(space=space, title='花园', category='travel', day='2026-03-12', latitude=30.5,
                    longitude=120.3, photos=[photo['id']])
        self.rejected(400, lambda: call(route, 'POST', body, other))
        self.rejected(400, lambda: call(route, 'POST', body | dict(latitude=99), a))
        self.rejected(400, lambda: call(route, 'POST', body | dict(day='2026-02-30'), a))
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        other_space = call('collections/spaces/records', 'POST', {}, admin)['id']
        private_photo = call(album, 'POST', dict(space=other_space, owner=first['record']['id']), admin,
                             [('photo', 'other.png', 'image/png', PHOTO)])
        try:
            self.rejected(404, lambda: call(route, 'POST', body | dict(photos=[private_photo['id']]), a))
        finally:
            call(album + '/' + private_photo['id'], 'DELETE', token=admin)
            call('collections/spaces/records/' + other_space, 'DELETE', token=admin)
        pin = call(route, 'POST', body, a)
        item = route + '/' + pin['id']
        self.assertEqual(pin, call(item, token=b))
        self.rejected(404, lambda: call(item, token=other))
        self.rejected(404, lambda: call(item, 'PATCH', dict(space=''), b))
        self.assertEqual(4, call(item, 'PATCH', dict(rating=4), b)['rating'])
        call(item, 'DELETE', token=b)
        self.assertEqual(photo, call(album + '/' + photo['id'], token=a))
        second_pin = call(route, 'POST', body, a)
        call(album + '/' + photo['id'], 'DELETE', token=a)
        linked = route + '/' + second_pin['id']
        self.assertEqual([], call(linked, token=b)['photos'])
        call(linked, 'DELETE', token=b)

    def test_album_location_upload_move_restore_and_clear(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        album = 'collections/album/records'
        capture = dict(latitude=-31.2, longitude=-121.4)
        manual = dict(latitude=29.62, longitude=115.51)
        owned = dict(space=first['record']['space'], owner=first['record']['id'])
        file = [('photo', 'location.png', 'image/png', PHOTO)]
        captured_at = '2024-02-29T23:45:00'
        row = call(album, 'POST', owned | dict(photoPoint=capture, capturedAt=captured_at), a, file)
        route = f"couple/album-location/{row['id']}"
        try:
            self.assertEqual(capture, row['confirmedPoint'])
            self.assertEqual(captured_at, call(album + '/' + row['id'], token=b)['capturedAt'])
            self.assertEqual(capture, row['photoPoint'])
            self.assertEqual('', row['city'])
            self.assertFalse(row['cityCenter'])
            moved = call(route, 'PUT', dict(mode='manual', confirmedPoint=manual), b)
            self.assertEqual(capture, moved['photoPoint'])
            self.assertEqual(manual, moved['confirmedPoint'])
            self.rejected(400, lambda: call(route, 'PUT', dict(mode='manual', confirmedPoint=dict(latitude=91, longitude=0)), a))
            self.rejected(403, lambda: call(route, 'DELETE', token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))
            restored = call(route, 'PUT', dict(mode='photo'), a)
            self.assertEqual(capture, restored['confirmedPoint'])
            self.assertEqual(row['photo'], restored['photo'])
            cleared = call(route, 'DELETE', token=b)
            self.assertEqual(captured_at, cleared['capturedAt'])
            self.assertFalse(cleared['confirmedPoint'])
            self.assertFalse(cleared['photoPoint'])
            self.assertEqual(capture, call(route, 'PUT', dict(mode='photo', photoPoint=capture), a)['confirmedPoint'])
        finally:
            call(album + '/' + row['id'], 'DELETE', token=a)

    def test_p2_footprints_edit_association_without_replacing_album_file(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        album = 'collections/album/records'
        row = call(album, 'POST', dict(space=first['record']['space'], owner=first['record']['id']), a,
                   [('photo', 'footprint.png', 'image/png', PHOTO)])
        route = f"couple/footprints/{row['id']}"
        point = dict(latitude=-31.2, longitude=-121.4)
        try:
            call(route, 'PUT', dict(city='测试城市', cityCenter=point, confirmedPoint=point, gpsSource='absent'), b)
            fetched = call(f"{album}/{row['id']}", token=a)
            self.assertEqual(point, fetched['confirmedPoint'])
            self.assertEqual('测试城市', fetched['city'])
            self.assertEqual(row['photo'], fetched['photo'])
            self.rejected(403, lambda: call(route, 'DELETE', token=os.environ['COUPLE_TEST_OUTSIDER_TOKEN']))
            cleared = call(route, 'DELETE', token=b)
            self.assertEqual('', cleared['city'])
            self.assertEqual(row['photo'], cleared['photo'])
        finally:
            call(f"{album}/{row['id']}", 'DELETE', token=a)

    def test_p2_completion_can_leave_memories_without_deleting_record(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'collections/checklist/records'
        item = call(route, 'POST', dict(title='测试完成记录', space=first['record']['space']), a)
        item_path = f"{route}/{item['id']}"
        try:
            finished = call(item_path, 'PATCH', dict(completed=True, completionNotes='测试笔记', completionKept=True),
                            b, [('completionMedia', 'video.mp4', 'video/mp4', VIDEO_HEADER)])
            self.assertTrue(finished['completionMedia'])
            current = call(item_path, token=a)
            self.assertTrue(current['completionKept'])
            self.assertEqual('测试笔记', current['completionNotes'])
            unkept = call(item_path, 'PATCH', dict(completionKept=False), a)
            self.assertTrue(unkept['completed'])
            self.assertEqual(finished['completionMedia'], unkept['completionMedia'])
            removed = call(item_path, 'PATCH', dict(completed=False), b)
            self.assertFalse(removed['completionKept'])
            self.assertEqual('', removed['completionNotes'])
            self.assertFalse(removed['completionMedia'])
        finally:
            call(item_path, 'DELETE', token=a)

    def test_letter_queue_contract(self):
        a, b = [user['token'] for user in self.members()]
        route = 'couple/letters'
        key = secrets.token_hex(8)[:15]
        path = route + '/' + key
        due = int(time.time() * 1000) + 3600000
        data = dict(body='\ufeff 明天见　', desktopTarget='letter', due=due)
        self.rejected(401, lambda: call(route))
        for token in (os.environ['COUPLE_TEST_OUTSIDER_TOKEN'], os.environ['COUPLE_TEST_ADMIN_TOKEN']):
            self.rejected(403, lambda: call(route, token=token))
            self.rejected(403, lambda: call(path, 'PUT', data, token))
            self.rejected(403, lambda: call(path, 'DELETE', token=token))
        for change in (dict(body='🌱' * 121), dict(body='　'), dict(body=42), dict(desktopTarget='hug'),
                       dict(due=str(due)), dict(due=due + 0.5), dict(due=4102444800001)):
            self.rejected(400, lambda: call(path, 'PUT', data | change, a))
        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: call(path, 'PUT', data, a), range(2)))
        self.assertEqual(results, [None, None])
        self.rejected(400, lambda: call(path, 'PUT', data | dict(body='改写'), a))
        self.rejected(400, lambda: call(path, 'PUT', data, b))
        earlier = secrets.token_hex(8)[:15]
        call(route + '/' + earlier, 'PUT', data | dict(body='🌱' * 120, due=due-1), a)
        rows = call(route, token=a)['items']
        self.assertEqual([(r['id'], r['body']) for r in rows if r['id'] in (earlier, key)],
                         [(earlier, '🌱' * 120), (key, '明天见')])
        for item in (path, route + '/' + earlier):
            call(item, 'DELETE', token=a)
            self.rejected(404, lambda: call(item, 'DELETE', token=a))

    def test_widget_letters_private_until_delivery(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'collections/messages/records'
        share = dict(space=first['record']['space'], owner=first['record']['id'], kind='share', body='抱抱')
        self.rejected(400, lambda: call(route, 'POST', share | dict(desktopTarget='hug', kind='text'), a))
        self.rejected(400, lambda: call(route, 'POST', share | dict(desktopTarget='random'), a))
        sent = call(route, 'POST', share | dict(desktopTarget='hug'), a)
        self.assertEqual('hug', call(f"{route}/{sent['id']}", token=b)['desktopTarget'])
        key = secrets.token_hex(8)[:15]
        endpoint = 'couple/letters/' + key
        letter = dict(body='明天见', desktopTarget='letter', due=int(time.time()*1000) + 3600000)
        self.rejected(400, lambda: call(endpoint, 'PUT', letter | dict(due=1), a))
        self.rejected(404, lambda: call(endpoint, 'PUT', letter | dict(desktopTarget='event:' + key), a))
        for _ in range(2):
            call(endpoint, 'PUT', letter, a)
        self.assertIn(key, [v['id'] for v in call('couple/letters', token=a)['items']])
        self.assertNotIn(key, [v['id'] for v in call('couple/letters', token=b)['items']])
        self.rejected(403, lambda: call('collections/widget_letters/records', token=b))
        self.rejected(404, lambda: call(route + '/' + key, token=b))
        self.rejected(404, lambda: call(endpoint, 'DELETE', token=b))
        call(endpoint, 'DELETE', token=a)
        self.assertNotIn(key, [v['id'] for v in call('couple/letters', token=a)['items']])

    def test_p2_desktop_photo_is_bound_to_original_share(self):
        first, second = self.members()
        a, b = first['token'], second['token']
        route = 'collections/messages/records'
        share = dict(space=first['record']['space'], owner=first['record']['id'], kind='share', desktopPhoto=True)
        self.rejected(400, lambda: call(route, 'POST', share | {'body': '无照片'}, a))
        posted = call(route, 'POST', share, a, [('media', 'desktop.png', 'image/png', PHOTO)])
        self.assertTrue(call(f"{route}/{posted['id']}", token=b)['desktopPhoto'])
        call(f"couple/recall/{posted['id']}", 'POST', {}, a)
        recalled = call(f"{route}/{posted['id']}", token=b)
        self.assertTrue(recalled['desktopPhoto'])
        self.assertTrue(recalled['recalled'])
        self.assertFalse(recalled['media'])


@unittest.skipUnless(os.environ.get('COUPLE_TEST_OTA_MANIFEST'), 'requires isolated OTA manifest')
class OtaTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        admin = os.environ['COUPLE_TEST_ADMIN_TOKEN']
        space = call('collections/spaces/records', token=admin)['items'][0]['id']
        cls.tokens = []
        for key in ('a', 'b', 'pending'):
            email = f'ota-qa-{key}@example.test'
            password = secrets.token_hex(12)
            call('collections/members/records', 'POST',
                 dict(email=email, displayName=f'OTA-{key}', space=space, mustChange=True,
                      password=password, passwordConfirm=password), admin)
            temporary = login(email, password)['token']
            if key == 'pending':
                cls.temporary = temporary
                continue
            changed = call('couple/password', 'POST',
                           {'oldPassword': password, 'password': password + '-changed'}, temporary)
            cls.tokens.append(changed['token'])
            cls.expired = temporary

    def test_latest_and_apk_require_member_and_current_release(self):
        manifest = Path(os.environ['COUPLE_TEST_OTA_MANIFEST'])
        member = self.tokens[0]
        latest = 'couple/updates/latest'
        apk = 'couple/updates/apk/14'
        release = dict(versionCode=14, versionName='0.1.0-alpha.12', sizeBytes=48_000_000,
                       sha256='a' * 64, notes='更新测试')

        def rejected(path, status, token=None):
            with self.assertRaises(HTTPError) as error:
                call(path, token=token)
            with error.exception as response:
                self.assertEqual(status, response.code)
                self.assertIn('no-store', response.headers['Cache-Control'])

        original = manifest.read_bytes()
        try:
            self.assertIsNone(call(latest, token=member))
            manifest.write_text(json.dumps({'highestVersionCode': 14, 'release': release}), encoding='utf-8')
            self.assertEqual(release, call(latest, token=member))
            with urlopen(Request(f'{URL}/api/{apk}', headers={'Authorization': member})) as response:
                self.assertEqual(f"/internal/twogether-ota/14/{release['sha256']}.apk",
                                 response.headers['X-Accel-Redirect'])
                self.assertIn('no-store', response.headers['Cache-Control'])
            for path in (latest, apk):
                for token in (None, 'invalid', self.expired):
                    rejected(path, 401, token)
                rejected(path, 403, os.environ['COUPLE_TEST_ADMIN_TOKEN'])
                rejected(path, 403, os.environ['COUPLE_TEST_OUTSIDER_TOKEN'])
                rejected(path, 403, self.temporary)
            rejected('couple/updates/apk/13', 404, member)
            manifest.write_text('{"highestVersionCode":14,"release":null}', encoding='utf-8')
            self.assertIsNone(call(latest, token=member))
            rejected(apk, 404, member)
            manifest.write_text('{', encoding='utf-8')
            rejected(latest, 503, member)
        finally:
            manifest.write_bytes(original)

    @unittest.skipUnless(os.environ.get('COUPLE_TEST_NGINX'), 'requires Nginx executable')
    def test_proxy_serves_current_apk_and_authenticated_range(self):
        from ota_proxy import proxy

        manifest = Path(os.environ['COUPLE_TEST_OTA_MANIFEST'])
        member, second = self.tokens
        payload = bytes(range(256)) * 186_000
        sha256 = hashlib.sha256(payload).hexdigest()
        release = dict(versionCode=14, versionName='0.1.0-alpha.12', sizeBytes=len(payload),
                       sha256=sha256, notes='代理续传测试')
        ota_root = manifest.parents[1]
        apks = ota_root / 'apk'
        apk = apks / '14' / f'{sha256}.apk'
        original = manifest.read_bytes()
        signer = 'b' * 64
        command = Path(__file__).resolve().parents[1] / 'deploy' / 'ota_release.py'
        publisher = [sys.executable, str(command)]

        def publish(candidate, data, success=True):
            header = candidate | dict(packageName='app.couplespace.twogether', signerSha256=signer)
            result = subprocess.run([*publisher, 'receive', str(ota_root)], input=json.dumps(header).encode() + b'\n' + data,
                                    capture_output=True, timeout=15)
            self.assertEqual(success, result.returncode == 0, result.stderr.decode())

        apks.mkdir()
        if os.name == 'posix':
            manifest.write_text(json.dumps({'highestVersionCode': 13, 'signerSha256': signer, 'release': None}),
                                encoding='utf-8')
        try:
            with proxy(os.environ['COUPLE_TEST_NGINX'], URL, ota_root / 'nginx', apks) as origin:
                version_url = origin + '/api/couple/updates/latest'
                download = origin + '/api/couple/updates/apk/14'
                headers = {'Authorization': member}
                with urlopen(Request(version_url, headers=headers)) as response:
                    self.assertEqual(204, response.status)
                if os.name == 'posix':
                    publish(release, payload)
                    publish(release | dict(versionCode=15), payload[:100], success=False)
                else:
                    apk.parent.mkdir()
                    apk.write_bytes(payload)
                    manifest.write_text(json.dumps({'highestVersionCode': 14, 'release': release}), encoding='utf-8')
                with urlopen(Request(version_url, headers=headers)) as response:
                    self.assertEqual(release, json.load(response))
                    self.assertIn('no-store', response.headers['Cache-Control'])
                with urlopen(Request(download, headers=headers)) as response:
                    self.assertEqual(200, response.status)
                    self.assertEqual(len(payload), int(response.headers['Content-Length']))
                    etag = response.headers['ETag']
                    self.assertRegex(etag, r'^"[^"]+"$')
                    self.assertEqual(sha256, hashlib.file_digest(response, 'sha256').hexdigest())
                ranged = {'Range': 'bytes=12345678-', 'If-Range': etag}
                with urlopen(Request(download, headers=ranged | {'Authorization': second})) as response:
                    self.assertEqual(206, response.status)
                    self.assertEqual(f'bytes 12345678-{len(payload)-1}/{len(payload)}', response.headers['Content-Range'])
                    self.assertEqual(payload[12_345_678:], response.read())
                    self.assertEqual(etag, response.headers['ETag'])
                    self.assertIn('no-store', response.headers['Cache-Control'])
                with urlopen(Request(download, headers=headers | ranged | {'If-Range': '"different"'})) as response:
                    self.assertEqual(200, response.status)
                for path, auth, status in [
                    (download, {}, 401),
                    (download, ranged | {'Authorization': 'invalid'}, 401),
                    (origin + f'/internal/twogether-ota/14/{sha256}.apk', headers, 404),
                ]:
                    with self.assertRaises(HTTPError) as error:
                        urlopen(Request(path, headers=auth))
                    with error.exception as response:
                        self.assertEqual(status, response.code)
                if os.name == 'posix':
                    subprocess.run([*publisher, 'withdraw', str(ota_root), '14'], check=True, capture_output=True, timeout=15)
                else:
                    manifest.write_text('{"highestVersionCode":14,"release":null}', encoding='utf-8')
                with self.assertRaises(HTTPError) as error:
                    urlopen(Request(download, headers=headers | ranged))
                with error.exception as response:
                    self.assertEqual(404, response.code)
        finally:
            manifest.write_bytes(original)


if __name__ == '__main__':
    from registration_test import RegistrationTest
    unittest.main()
