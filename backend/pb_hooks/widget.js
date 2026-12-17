const { requireMember, scopedRecord } = require(__hooks + '/records.js');

exports.validateTarget = (app, space, target) => {
    if (target === 'letter' || target === 'hug') return;
    if (!/^(event|date):[a-z0-9]{15}$/.test(target)) throw new BadRequestError('Invalid desktop target.');
    const [type, id] = target.split(':');
    const row = scopedRecord(app, type === 'event' ? 'shared_events' : 'dates', id, space);
    if (type === 'event' ? row.getBool('deleted') : row.getString('kind') !== 'anniversary') throw new NotFoundError();
};

const own = 'owner = {:owner} && space = {:space}';
const byId = (app, table, id) => app.findRecordsByFilter(table, 'id = {:id}', '', 1, 0, { id })[0];
const sender = (e) => ({ owner: e.auth.id, space: requireMember(e) });

exports.list = (e) => e.json(200, {
    items: e.app.findRecordsByFilter('widget_letters', own, 'due', 0, 0, sender(e)),
});

exports.schedule = (e) => {
    const member = sender(e);
    const id = e.request.pathValue('id');
    const { body, due, desktopTarget } = e.requestInfo().body;
    if (!/^[a-z0-9]{15}$/.test(id) || typeof body !== 'string' || !body.trim() || body.length > 240 ||
        typeof desktopTarget !== 'string' || desktopTarget === 'hug' || !Number.isSafeInteger(due)) {
        throw new BadRequestError('Invalid letter.');
    }
    e.app.runInTransaction((tx) => {
        const existing = byId(tx, 'widget_letters', id);
        if (existing) {
            if (existing.getString('owner') === member.owner && existing.getString('space') === member.space &&
                existing.getString('body') === body.trim() && existing.getInt('due') === due &&
                existing.getString('desktopTarget') === desktopTarget) return;
            throw new BadRequestError('Letter already scheduled.');
        }
        if (due <= Date.now() || due > 4102444800000 || byId(tx, 'messages', id)) throw new BadRequestError('Invalid delivery time.');
        exports.validateTarget(tx, member.space, desktopTarget);
        const row = new Record(tx.findCollectionByNameOrId('widget_letters'));
        for (const [k, v] of Object.entries({ ...member, id, body: body.trim(), due, desktopTarget })) row.set(k, v);
        tx.save(row);
    });
    return e.noContent(204);
};

exports.cancel = (e) => {
    const args = { ...sender(e), id: e.request.pathValue('id') };
    e.app.runInTransaction((tx) => {
        const row = tx.findRecordsByFilter('widget_letters', own + ' && id = {:id}', '', 1, 0, args)[0];
        if (!row) throw new NotFoundError();
        tx.delete(row);
    });
    return e.noContent(204);
};

exports.deliver = (app, now) => {
    const due = app.findRecordsByFilter('widget_letters', 'due <= {:now}', 'due', 100, 0, { now });
    for (const item of due) {
        try {
            app.runInTransaction((tx) => {
                const row = byId(tx, 'widget_letters', item.id);
                if (!row || row.getInt('due') > now) return;
                const owner = byId(tx, 'members', row.getString('owner'));
                if (owner && owner.getString('space') === row.getString('space') && !byId(tx, 'messages', row.id)) {
                    const message = new Record(tx.findCollectionByNameOrId('messages'));
                    message.set('id', row.id);
                    message.set('kind', 'share');
                    for (const key of ['space', 'owner', 'body', 'desktopTarget']) message.set(key, row.getString(key));
                    tx.save(message);
                }
                tx.delete(row);
            });
        } catch (err) {
            app.logger().error('Letter delivery failed', 'id', item.id, 'error', String(err));
        }
    }
};
