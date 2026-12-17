routerAdd('POST', '/api/couple/provision', (e) => {
    const input = e.requestInfo().body;
    const users = [input.first, input.second];
    const normalized = (value) => typeof value === 'string' ? value.trim().toLowerCase() : '';
    const valid = (user) => user && (normalized(user.email) || normalized(user.username)) && typeof user.name === 'string' &&
        typeof user.password === 'string' && user.password.length >= 12 && user.password.length <= 72;
    if (!users.every(valid) || users[0].password === users[1].password) throw new BadRequestError('Invalid member details.');
    for (const field of ['email', 'username']) {
        const value = normalized(users[0][field]);
        if (value && value === normalized(users[1][field])) throw new BadRequestError('Invalid member details.');
    }
    e.app.runInTransaction((tx) => {
        if (tx.findRecordsByFilter('spaces', '', '', 1, 0).length || tx.findRecordsByFilter('members', '', '', 1, 0).length) {
            throw new BadRequestError('This instance is already provisioned.');
        }
        const space = new Record(tx.findCollectionByNameOrId('spaces'));
        tx.save(space);
        const members = tx.findCollectionByNameOrId('members');
        for (const user of users) {
            const record = new Record(members);
            record.setEmail(normalized(user.email));
            record.set('username', normalized(user.username));
            record.setPassword(user.password);
            record.set('displayName', user.name);
            record.set('space', space.id);
            record.set('mustChange', true);
            tx.save(record);
        }
    });
    return e.noContent(204);
}, $apis.requireSuperuserAuth());

routerAdd('POST', '/api/couple/password', (e) => {
    const input = e.requestInfo().body;
    if (typeof input.oldPassword !== 'string' || typeof input.password !== 'string' ||
        input.password.length < 8 || input.password.length > 72 || input.password === input.oldPassword) {
        throw new BadRequestError('Choose a new password of 8–72 characters.');
    }
    let token;
    e.app.runInTransaction((tx) => {
        const member = tx.findRecordById('members', e.auth.id);
        if ((!member.getString('space') && !member.getString('pairingStage')) || !member.validatePassword(input.oldPassword)) {
            throw new BadRequestError('Incorrect current password.');
        }
        member.setPassword(input.password);
        member.set('mustChange', false);
        tx.save(member);
        token = member.newAuthToken();
    });
    return e.json(200, { token });
}, $apis.requireAuth('members'));

routerAdd('POST', '/api/couple/recall/{id}', (e) => {
    const { requireMember, scopedRecord } = require(`${__hooks}/records.js`);
    const space = requireMember(e);
    e.app.runInTransaction((tx) => {
        const message = scopedRecord(tx, 'messages', e.request.pathValue('id'), space);
        if (message.getString('owner') !== e.auth.id) throw new ForbiddenError();
        if (['location_exchange', 'period'].includes(message.getString('kind'))) throw new BadRequestError('Use the card action.');
        if (message.getBool('recalled')) return;
        message.set('body', '');
        message.set('media', []);
        message.set('cloudMedia', []);
        message.set('reply', '');
        message.set('keptBy', '');
        message.set('keptAt', '');
        message.set('reactions', null);
        message.set('recalled', true);
        tx.save(message);
    });
    return e.noContent(204);
}, $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/reaction/{id}', (e) => {
    const { requireMember, scopedRecord } = require(`${__hooks}/records.js`);
    const space = requireMember(e);
    const emoji = e.requestInfo().body.emoji;
    if (!['', '❤️', '🥰', '😂', '👍', '😮', '😢'].includes(emoji)) throw new BadRequestError('Invalid reaction.');
    let message;
    e.app.runInTransaction((tx) => {
        message = scopedRecord(tx, 'messages', e.request.pathValue('id'), space);
        if (message.getBool('recalled') || !['text', 'image', 'voice', 'share'].includes(message.getString('kind'))) {
            throw new BadRequestError('Reactions are unavailable for this message.');
        }
        const reactions = JSON.parse(message.getString('reactions') || 'null') || {};
        const owner = e.auth.id;
        if ((reactions[owner] || '') === emoji) return;
        if (emoji) reactions[owner] = emoji;
        else delete reactions[owner];
        message.set('reactions', Object.keys(reactions).length ? reactions : null);
        tx.save(message);
    });
    return e.json(200, message);
}, $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/share/{id}/keep', (e) => {
    return require(`${__hooks}/records.js`).keepShare(e, true);
}, $apis.requireAuth('members'));

routerAdd('DELETE', '/api/couple/share/{id}/keep', (e) => {
    return require(`${__hooks}/records.js`).keepShare(e, false);
}, $apis.requireAuth('members'));

routerAdd('POST', '/api/couple/read', (e) => {
    const { requireMember, scopedRecord } = require(`${__hooks}/records.js`);
    const space = requireMember(e);
    const ids = e.requestInfo().body.ids;
    if (!Array.isArray(ids) || !ids.length || ids.length > 40 || ids.some(id => typeof id !== 'string')) throw new BadRequestError();
    e.app.runInTransaction((tx) => {
        for (const id of ids) {
            const message = scopedRecord(tx, 'messages', id, space);
            if (message.getString('owner') === e.auth.id) throw new BadRequestError();
            const matches = tx.findRecordsByFilter('receipts', 'owner = {:owner} && message = {:message}', '', 1, 0,
                { owner: e.auth.id, message: id });
            if (matches.length) continue;
            const receipt = new Record(tx.findCollectionByNameOrId('receipts'));
            receipt.set('owner', e.auth.id);
            receipt.set('space', space);
            receipt.set('message', id);
            receipt.set('cursor', `${message.getString('created')} ${id}`);
            tx.save(receipt);
        }
    });
    return e.noContent(204);
}, $apis.requireAuth('members'));

onRecordCreateRequest((e) => {
    const { requireMember, scopedRecord } = require(`${__hooks}/records.js`);
    const space = requireMember(e);
    const reply = e.record.getString('reply');
    if (reply) scopedRecord(e.app, 'messages', reply, space);
    const kind = e.record.getString('kind');
    if (['location_exchange', 'period'].includes(kind)) throw new BadRequestError('Use the card action.');
    e.record.set('locationState', '');
    e.record.set('periodState', '');
    const hasBody = Boolean(e.record.getString('body').trim());
    const files = e.record.getUnsavedFiles('media');
    const refs = require(__hooks + '/cloud_media.js').refs(e.record);
    const file = files.length ? files[0].name : refs.length ? 'cloud.' + refs[0].ext : '';
    const expectedFile = kind === 'voice' ? /\.(m4a|mp4)$/i : /\.(jpg|jpeg|png|webp|gif|heic|heif|avif)$/i;
    const validFile = expectedFile.test(file);
    const valid = kind === 'share' ? (!file && hasBody) || validFile :
        kind === 'text' ? hasBody && !file : !hasBody && validFile;
    if (!valid || files.length + refs.length > 1) {
        throw new BadRequestError('Invalid message content.');
    }
    if (e.record.getBool('desktopPhoto') && (kind !== 'share' || !validFile)) {
        throw new BadRequestError('Desktop sharing requires a photo.');
    }
    const target = e.record.getString('desktopTarget');
    if (target) {
        if (kind !== 'share' || (file && !e.record.getBool('desktopPhoto')) || (target === 'hug' && file)) {
            throw new BadRequestError('Invalid desktop share.');
        }
        require(__hooks + '/widget.js').validateTarget(e.app, space, target);
    }
    e.record.set('keptBy', '');
    e.record.set('keptAt', '');
    e.record.set('reactions', null);
    e.record.set('recalled', false);
    e.next();
}, 'messages');

onRecordCreateRequest((e) => {
    require(`${__hooks}/records.js`).validateDate(e.record.getString('day'));
    e.next();
}, 'dates');

onRecordUpdateRequest((e) => {
    const day = e.record.getString(e.record.collection().name === 'spaces' ? 'started' : 'day');
    // A cover may be set before either member has chosen the relationship date.
    if (e.record.collection().name !== 'spaces' || 'started' in e.requestInfo().body) {
        require(`${__hooks}/records.js`).validateDate(day);
    }
    e.next();
}, 'dates', 'spaces');

onRecordCreateRequest((e) => {
    require(`${__hooks}/records.js`).validateJournal(e.record);
    e.next();
}, 'journals');

onRecordUpdateRequest((e) => {
    require(`${__hooks}/records.js`).validateJournal(e.record);
    e.next();
}, 'journals');
