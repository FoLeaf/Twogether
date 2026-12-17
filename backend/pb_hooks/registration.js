const validUsername = name => /^[a-z0-9㐀-䶿一-鿿][a-z0-9㐀-䶿一-鿿_.-]{1,31}$/.test(name) &&
    (name.length >= 3 || /[㐀-䶿一-鿿]/.test(name));
const idPattern = /^[a-z0-9]{15}$/;
const find = (app, table, field, value) =>
    app.findRecordsByFilter(table, field + ' = {:value}', '', 1, 0, { value })[0];

function savePortrait(app, member, avatar) {
    const row = find(app, 'portraits', 'owner', member.id) || new Record(app.findCollectionByNameOrId('portraits'));
    row.id = member.id;
    row.set('owner', member.id);
    row.set('name', member.getString('displayName'));
    row.set('bear', member.getString('gender') === 'male');
    if (avatar) row.set('avatar', avatar);
    app.save(row);
    return row;
}
exports.savePortrait = savePortrait;

exports.profile = e => {
    const input = e.requestInfo().body;
    const username = typeof input.username === 'string' ? input.username.trim().toLowerCase() : '';
    if (username && !validUsername(username)) throw new BadRequestError();
    const files = e.request.header.get('Content-Type').startsWith('multipart/') ? e.findUploadedFiles('avatar') : [];
    if (files.length > 1) throw new BadRequestError();
    let result;
    e.app.runInTransaction(tx => {
        const member = account(tx, e.auth.id);
        if (!username && !files.length) throw new BadRequestError();
        if (username && username !== member.getString('username')) {
            const other = find(tx, 'members', 'username', username);
            if (other && other.id !== member.id) return;
            member.set('username', username);
            member.set('displayName', username);
            tx.save(member);
        }
        result = savePortrait(tx, member, files[0]);
    });
    return result ? e.json(200, result) : e.json(409, { code: 'username_taken' });
};

exports.register = (e) => {
    const input = e.requestInfo().body;
    const invite = $os.getenv('COUPLE_INVITE_CODE').trim();
    if (!invite) return e.json(403, { code: 'registration_disabled' });
    if (typeof input.inviteCode !== 'string' || input.inviteCode.trim() !== invite) {
        return e.json(400, { code: 'invalid_invite' });
    }
    const username = typeof input.username === 'string' ? input.username.trim().toLowerCase() : '';
    if (!validUsername(username)) return e.json(400, { code: 'invalid_username' });
    if (!['female', 'male'].includes(input.gender)) return e.json(400, { code: 'invalid_gender' });
    const password = input.password;
    if (typeof password !== 'string' || !password.trim() || Array.from(password).length < 8 ||
        password.length > 72 || encodeURIComponent(password).replace(/%[0-9A-F]{2}/g, 'x').length > 72) {
        return e.json(400, { code: 'invalid_password' });
    }
    if (password !== input.passwordConfirm) return e.json(400, { code: 'password_mismatch' });
    const member = new Record(e.app.findCollectionByNameOrId('members'));
    member.set('username', username);
    member.set('displayName', username);
    member.set('pairingStage', 'start');
    member.set('gender', input.gender);
    member.set('periodMode', input.gender === 'female' ? 'complete' : 'care');
    member.setPassword(password);
    try {
        e.app.runInTransaction(tx => {
            tx.save(member);
            savePortrait(tx, member);
        });
    } catch (err) {
        if (find(e.app, 'members', 'username', username)) return e.json(409, { code: 'username_taken' });
        throw err;
    }
    return e.json(201, { token: member.newAuthToken(), record: member });
};

function account(app, id) {
    const member = app.findRecordById('members', id);
    if (member.getBool('mustChange') || !member.getString('gender') ||
        (!member.getString('space') && !member.getString('pairingStage'))) throw new ForbiddenError();
    return member;
}

function state(app, member) {
    const space = member.getString('space');
    const result = { space, stage: member.getString('pairingStage'), incoming: [], outgoing: null };
    if (space) return result;
    const requests = app.findRecordsByFilter('pair_requests', 'sender = {:me} || recipient = {:me}',
        '-created', 0, 0, { me: member.id });
    for (const row of requests) {
        const mine = row.getString('sender') === member.id;
        const other = app.findRecordById('members', row.getString(mine ? 'recipient' : 'sender'));
        const data = { id: row.id, uid: other.id, name: other.getString('displayName') };
        if (mine) result.outgoing = data;
        else result.incoming.push(data);
    }
    return result;
}

exports.status = e => e.json(200, state(e.app, account(e.app, e.auth.id)));

function invite(tx, me, uid) {
    if (typeof uid !== 'string' || !idPattern.test(uid) || uid === me.id) throw new BadRequestError();
    const other = find(tx, 'members', 'id', uid);
    if (!other) throw new NotFoundError();
    if (other.getString('space') || other.getBool('mustChange') ||
        !other.getString('pairingStage') || !other.getString('gender')) return 'unavailable';
    const pending = find(tx, 'pair_requests', 'sender', me.id);
    if (pending) return pending.getString('recipient') === uid ? '' : 'pending';
    const reverse = find(tx, 'pair_requests', 'sender', uid);
    if (reverse && reverse.getString('recipient') === me.id) return 'incoming';
    const row = new Record(tx.findCollectionByNameOrId('pair_requests'));
    row.set('sender', me.id);
    row.set('recipient', uid);
    tx.save(row);
    return '';
}

function accept(tx, me, row) {
    const other = account(tx, row.getString('sender'));
    if (other.getString('space') || !other.getString('pairingStage')) return 'unavailable';
    const space = new Record(tx.findCollectionByNameOrId('spaces'));
    tx.save(space);
    for (const user of [me, other]) {
        user.set('space', space.id);
        user.set('pairingStage', '');
        tx.save(user);
    }
    const all = tx.findRecordsByFilter('pair_requests',
        'sender = {:a} || sender = {:b} || recipient = {:a} || recipient = {:b}',
        '', 0, 0, { a: me.id, b: other.id });
    for (const request of all) tx.delete(request);
    return '';
}

exports.change = (e) => {
    const { action, uid, requestId } = e.requestInfo().body;
    let conflict = '';
    e.app.runInTransaction(tx => {
        // Reload both accounts under the same write transaction. A second acceptance cannot replace a space.
        const me = account(tx, e.auth.id);
        if (me.getString('space')) {
            conflict = 'paired';
        } else if (action === 'skip') {
            me.set('pairingStage', 'skipped');
            tx.save(me);
        } else if (action === 'invite') {
            conflict = invite(tx, me, uid);
        } else {
            if (!['cancel', 'decline', 'accept'].includes(action) || typeof requestId !== 'string' ||
                !idPattern.test(requestId)) throw new BadRequestError();
            const row = find(tx, 'pair_requests', 'id', requestId);
            if (!row || row.getString(action === 'cancel' ? 'sender' : 'recipient') !== me.id) throw new NotFoundError();
            if (action === 'accept') conflict = accept(tx, me, row);
            else tx.delete(row);
        }
    });
    if (conflict) return e.json(409, { code: conflict });
    return exports.status(e);
};
