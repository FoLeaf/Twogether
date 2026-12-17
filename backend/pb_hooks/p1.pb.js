onRecordCreateRequest((e) => {
    const title = e.record.getString('title').trim();
    if (!title) throw new BadRequestError('Choose a name for the item.');
    e.record.set('title', title);
    require(__hooks + '/records.js').validateCompletion(e.record);
    e.next();
}, 'checklist');

onRecordUpdateRequest((e) => {
    const title = e.record.getString('title').trim();
    if (!title) throw new BadRequestError('Choose a name for the item.');
    e.record.set('title', title);
    require(__hooks + '/records.js').validateCompletion(e.record);
    e.next();
}, 'checklist');

routerAdd('PUT', '/api/couple/mood', (e) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const body = e.requestInfo().body;
    const owner = e.auth.id;
    const now = Date.now();
    const offset = 8 * 3600000;
    const day = new Date(now + offset).toISOString().slice(0, 10);
    if (body.day !== day || typeof body.status !== 'string' || Array.from(body.status).length > 60) {
        throw new BadRequestError('Invalid day or status.');
    }
    const expires = new Date(Date.parse(day + 'T00:00:00Z') + 86400000 - offset).toISOString();
    let result;
    e.app.runInTransaction((tx) => {
        const existing = tx.findRecordsByFilter('moods', 'owner = {:owner}', '', 1, 0, { owner })[0];
        const record = existing || new Record(tx.findCollectionByNameOrId('moods'));
        record.set('space', space);
        record.set('owner', owner);
        record.set('day', day);
        record.set('expires', expires);
        record.set('mood', body.mood);
        record.set('status', body.status.trim());
        tx.save(record);
        result = record;
    });
    return e.json(200, result);
}, $apis.requireAuth('members'));

routerAdd('DELETE', '/api/couple/mood/{day}', (e) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const owner = e.auth.id;
    const day = e.request.pathValue('day');
    e.app.runInTransaction((tx) => {
        const rows = tx.findRecordsByFilter('moods', 'space = {:space} && owner = {:owner} && day = {:day}', '', 1, 0, { space, owner, day });
        if (rows.length) tx.delete(rows[0]);
    });
    return e.noContent(204);
}, $apis.requireAuth('members'));

cronAdd('expire-moods', '* * * * *', () => {
    const now = new Date().toISOString().replace('T', ' ');
    $app.db().newQuery('DELETE FROM moods WHERE expires <= {:now}').bind({ now }).execute();
});
