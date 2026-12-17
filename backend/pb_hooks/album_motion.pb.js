routerAdd('GET', '/api/couple/album-motion', (e) => {
    require(__hooks + '/records.js').requireMember(e);
    return e.json(200, {version: 1});
}, $apis.requireAuth('members'));

// A timestamp is a short owner-device lease. 1 means detector v1 found no video.
routerAdd('POST', '/api/couple/album-motion/{id}/scan', (e) => {
    const records = require(__hooks + '/records.js');
    const space = records.requireMember(e);
    const done = e.requestInfo().body.done === true;
    let state = 'busy';
    e.app.runInTransaction(tx => {
        const row = records.scopedRecord(tx, 'album', e.request.pathValue('id'), space);
        if (row.getString('owner') !== e.auth.id) throw new ForbiddenError();
        const scan = row.getInt('motionScan');
        if (row.getInt('mediaRevision') || row.getString('contentKey') || scan === 1) {
            state = 'done';
        } else if (done || scan <= Date.now()) {
            row.set('motionScan', done ? 1 : Date.now() + 600000);
            tx.save(row);
            state = done ? 'done' : 'claimed';
        }
    });
    return e.json(200,{state});
}, $apis.requireAuth('members'));

// Updates to the media tuple must go through a revision check. The existing
// location handlers use tx.save and never accept replacement media fields.
onRecordUpdateRequest((e) => {
    const body = e.requestInfo().body;
    if (Object.keys(body).some(k => /^(motion|cloudMedia|contentKey|mediaRevision|photo$|photo[+-])/.test(k)))
        throw new ForbiddenError();
    e.next();
}, 'album');

routerAdd('PUT', '/api/couple/album-motion/{id}', (e) => {
    const records = require(__hooks + '/records.js');
    const media = require(__hooks + '/cloud_media.js');
    const space = records.requireMember(e);
    const id = e.request.pathValue('id');
    const input = e.requestInfo().body;
    const row = records.scopedRecord(e.app, 'album', id, space);
    const check = r => {
        if (r.getString('owner') !== e.auth.id) throw new ForbiddenError();
        if (r.getInt('mediaRevision') !== input.expectedRevision) throw new ApiError(409, 'Album changed.');
    };
    check(row);
    const current = row.getString('motion');
    const live = current && current !== 'null';
    if (live ? input.motion !== null : input.motion?.source !== 'embedded')
        throw new BadRequestError('Invalid conversion.');
    if (!Array.isArray(input.cloudMedia) || input.cloudMedia.length !== 1 ||
        !input.cloudMedia[0].preview || !/^[a-f0-9]{64}$/.test(input.contentKey))
        throw new BadRequestError('Invalid replacement.');
    const apply = r => {
        r.set('photo', '');
        r.set('cloudMedia', input.cloudMedia);
        r.set('motion', input.motion);
        r.set('contentKey', input.contentKey);
        r.set('mediaRevision', input.expectedRevision + 1);
    };
    apply(row);
    media.validate(e, row, true);
    let result;
    e.app.runInTransaction(tx => {
        result = records.scopedRecord(tx, 'album', id, space);
        check(result);
        apply(result);
        tx.save(result);
    });
    return e.json(200, result);
}, $apis.requireAuth('members'));
