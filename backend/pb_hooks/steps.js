const collection = 'daily_steps';
const find = (tx, owner) => tx.findRecordsByFilter(collection, 'owner = {:owner}', '', 1, 0, { owner })[0];
const today = (now) => new Date(now + 8 * 60 * 60 * 1000).toISOString().slice(0, 10);

function snapshot(record, day) {
    const current = record?.getString('day') === day;
    return {
        goal: record?.getInt('goal') || 0,
        sharing: record?.getBool('sharing') || false,
        version: record?.getInt('version') || 0,
        day,
        count: current && record.getBool('available') ? record.getInt('count') : null,
        updated: current ? record.getInt('synced') : 0,
    };
}

function clearDay(record) {
    record.set('count', 0);
    record.set('day', '');
    record.set('available', false);
    record.set('synced', 0);
}

exports.handle = (e, action) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const owner = e.auth.id;
    const input = e.requestInfo().body;
    let result;
    e.app.runInTransaction(tx => {
        const now = Date.now();
        const day = today(now);
        let record = find(tx, owner);
        if (action === 'configure') {
            if (!Number.isSafeInteger(input.goal) || input.goal < 1 || input.goal > 10_000_000 || typeof input.sharing !== 'boolean') {
                throw new BadRequestError('Invalid step goal.');
            }
            if (!record) {
                record = new Record(tx.findCollectionByNameOrId(collection));
                record.set('owner', owner);
            }
            if (record.getBool('sharing') !== input.sharing) {
                record.set('version', record.getInt('version') + 1);
                clearDay(record);
            }
            record.set('goal', input.goal);
            record.set('sharing', input.sharing);
            if (validKey(input.revokeKey)) record.set('revokeHash', $security.sha256(input.revokeKey));
            tx.save(record);
        }
        if (action === 'upload') {
            if (!record?.getBool('sharing') || record.getInt('version') !== input.version || input.day !== day) {
                throw new ApiError(409, 'Step sharing or day changed.');
            }
            if (input.count !== null && (!Number.isSafeInteger(input.count) || input.count < 0)) throw new BadRequestError();
            record.set('day', day);
            record.set('available', input.count !== null);
            record.set('count', input.count ?? 0);
            record.set('synced', now);
            tx.save(record);
        }
        const partner = tx.findRecordsByFilter('members', 'space = {:space} && id != {:owner} && mustChange = false',
            '', 1, 0, { space, owner })[0];
        const another = partner && find(tx, partner.id);
        const shared = another?.getBool('sharing') ? snapshot(another, day) : null;
        if (shared) {
            delete shared.version;
            delete shared.sharing;
        }
        result = { own: snapshot(record, day), partner: shared };
    });
    e.response.header().set('Cache-Control', 'no-store');
    return e.json(200, result);
};

function validKey(key) {
    return typeof key === 'string' && /^[a-f0-9]{64}$/.test(key);
}

exports.revoke = (e) => {
    const key = e.requestInfo().body.key;
    if (validKey(key)) e.app.runInTransaction(tx => {
        const record = tx.findRecordsByFilter(collection, 'revokeHash = {:hash}', '', 1, 0, { hash: $security.sha256(key) })[0];
        if (record?.getBool('sharing')) {
            record.set('sharing', false);
            record.set('version', record.getInt('version') + 1);
            clearDay(record);
            tx.save(record);
        }
    });
    return e.noContent(204);
};
