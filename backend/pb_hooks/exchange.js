const kind = 'location_exchange';
const points = 'exchange_points';
const lifetime = 24 * 60 * 60 * 1000;

function expire(tx, message, coordinates) {
    message.set('locationState', 'expired');
    tx.save(message);
    tx.delete(coordinates);
}

exports.handle = (e, action) => {
    const records = require(__hooks + '/records.js');
    const location = require(__hooks + '/location.js');
    const space = records.requireMember(e);
    const id = e.request.pathValue('id');
    const member = e.auth.id;
    location.validateId(id);
    let point;
    if (action === 'start' || action === 'respond') {
        const input = e.requestInfo().body;
        location.validatePoint(input);
        point = { latitude: input.latitude, longitude: input.longitude, accuracy: input.accuracy, approximate: input.approximate };
    }
    let result;
    e.app.runInTransaction((tx) => {
        let message = tx.findRecordsByFilter('messages', 'id = {:id} && space = {:space}', '', 1, 0, { id, space })[0];
        if (!message && action === 'start') {
            message = new Record(tx.findCollectionByNameOrId('messages'));
            message.id = id;
            message.set('space', space);
            message.set('owner', member);
            message.set('kind', kind);
            message.set('locationState', 'waiting');
            tx.save(message);
            const coordinates = new Record(tx.findCollectionByNameOrId(points));
            coordinates.id = id;
            coordinates.set('expires', Date.now() + lifetime);
            coordinates.set('first', point);
            tx.save(coordinates);
            result = { state: 'waiting' };
            return;
        }
        if (!message || message.getString('kind') !== kind) throw new NotFoundError();
        const initiator = message.getString('owner') === member;
        if ((action === 'start' || action === 'withdraw') && !initiator) throw new ForbiddenError();
        if (action === 'respond' && initiator) throw new ForbiddenError();
        let state = message.getString('locationState');
        if (state === 'expired' || state === 'withdrawn') {
            result = { state };
            return;
        }
        const coordinates = tx.findRecordById(points, id);
        if (coordinates.getInt('expires') <= Date.now()) {
            expire(tx, message, coordinates);
            result = { state: 'expired' };
            return;
        }
        if (action === 'withdraw') {
            if (state !== 'waiting') throw new ApiError(409, 'Exchange already completed.');
            state = 'withdrawn';
            message.set('locationState', state);
            tx.save(message);
            tx.delete(coordinates);
        } else if (action === 'respond' && state === 'waiting') {
            coordinates.set('second', point);
            tx.save(coordinates);
            state = 'unlocked';
            message.set('locationState', state);
            tx.save(message);
        }
        result = { state };
        if (action === 'status' || (action === 'view' && state === 'unlocked')) {
            result.remaining = Math.max(0, coordinates.getInt('expires') - Date.now());
        }
        if (action === 'view' && state === 'unlocked') {
            result.point = JSON.parse(coordinates.getString(initiator ? 'second' : 'first'));
        }
    });
    e.response.header().set('Cache-Control', 'no-store');
    return e.json(200, result);
};

exports.prune = (app) => {
    app.runInTransaction((tx) => {
        const now = Date.now();
        for (const coordinates of tx.findAllRecords(points, $dbx.exp('expires <= {:now}', { now }))) {
            expire(tx, tx.findRecordById('messages', coordinates.id), coordinates);
        }
    });
};
