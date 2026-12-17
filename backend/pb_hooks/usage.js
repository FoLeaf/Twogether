const profiles = 'usage_profiles';
const events = 'usage_events';
const day = 86_400_000;
const beijing = 28_800_000;

const cutoff = (now) => Math.floor((now + beijing) / day) * day - beijing - 6 * day;
const profile = (app, owner) => app.findRecordsByFilter(profiles, 'owner = {:owner}', '', 1, 0, { owner })[0];
const options = (record) => record
    ? JSON.parse(record.getString('settings'))
    : { apps: [], opens: false, duration: false };
const publicSettings = (record) => ({ ...options(record), version: record?.getInt('version') || 0 });
const active = (settings) => settings.apps.length > 0 && (settings.opens || settings.duration);
const validKey = (key) => typeof key === 'string' && /^[a-f0-9]{64}$/.test(key);

function configure(tx, record, owner, input, now) {
    const { apps, opens, duration } = input;
    if (!Array.isArray(apps) || typeof opens !== 'boolean' || typeof duration !== 'boolean') {
        throw new BadRequestError('Invalid usage sharing settings.');
    }
    const seen = new Set();
    for (const app of apps) {
        if (!app || typeof app.package !== 'string' || app.package.length > 180 ||
            !/^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)*$/.test(app.package) || seen.has(app.package) ||
            typeof app.label !== 'string' || !app.label.trim() || app.label.length > 80) {
            throw new BadRequestError('Invalid app.');
        }
        seen.add(app.package);
    }
    const previous = options(record);
    const previousByName = new Map(previous.apps.map(app => [app.package, app]));
    const chosen = [...apps].sort((a, b) => a.package.localeCompare(b.package)).map(app => {
        const old = previousByName.get(app.package);
        return {
            package: app.package, label: app.label.trim(),
            openSince: opens ? old?.openSince || now : 0,
            durationSince: duration ? old?.durationSince || now : 0,
        };
    });
    const settings = { apps: chosen, opens, duration };
    const revokeHash = validKey(input.revokeKey) ? $security.sha256(input.revokeKey) : record?.getString('revokeHash') || '';
    if (JSON.stringify(settings) === JSON.stringify(previous) && revokeHash === (record?.getString('revokeHash') || '')) return record;
    const updated = record || new Record(tx.findCollectionByNameOrId(profiles));
    updated.set('owner', owner);
    updated.set('settings', settings);
    updated.set('revokeHash', revokeHash);
    updated.set('version', updated.getInt('version') + 1);
    if (!active(previous) || !active(settings)) updated.set('synced', 0);
    tx.save(updated);
    return updated;
}

function scopeFor(app, kind) {
    if (kind === 'open') return app?.openSince || 0;
    if (kind === 'duration') return app?.durationSince || 0;
    return 0;
}

function saveEvents(tx, record, owner, input, now) {
    if (!record || input.version !== record.getInt('version')) throw new ApiError(409, 'Sharing settings changed.');
    if (!Array.isArray(input.events) || input.events.length > 250) throw new BadRequestError('Invalid usage events.');
    const settings = options(record);
    if (!active(settings)) return;
    const byName = new Map(settings.apps.map(app => [app.package, app]));
    for (const event of input.events) {
        if (!event) continue;
        const { start, end, kind } = event;
        const app = byName.get(event.package);
        const since = scopeFor(app, kind);
        if (!since || !Number.isSafeInteger(start) || !Number.isSafeInteger(end) || start < Math.max(since, cutoff(now)) ||
            end > now + 5_000 || end < start || (kind === 'open' ? end !== start : end === start || end - start > day)) continue;
        const key = { owner, app: app.package, kind, start };
        const saved = tx.findRecordsByFilter(events, 'owner = {:owner} && app = {:app} && kind = {:kind} && start = {:start}',
            '', 1, 0, key)[0];
        if (saved && saved.getInt('end') >= end) continue;
        const value = saved || new Record(tx.findCollectionByNameOrId(events));
        for (const field of ['owner', 'app', 'kind', 'start']) value.set(field, key[field]);
        value.set('end', end);
        tx.save(value);
    }
    record.set('synced', now);
    tx.save(record);
}

function partnerRows(tx, owner, space, now, limit) {
    const member = tx.findRecordsByFilter('members', 'space = {:space} && id != {:owner} && mustChange = false', '', 1, 0, { space, owner })[0];
    if (!member) return null;
    const other = profile(tx, member.id);
    const settings = options(other);
    if (!active(settings)) return null;
    const byName = new Map(settings.apps.map(app => [app.package, app]));
    const stored = tx.findRecordsByFilter(events, 'owner = {:owner} && start >= {:cutoff}', '-start,-id', 0, 0,
        { owner: member.id, cutoff: cutoff(now) });
    const visible = [];
    for (const row of stored) {
        const app = byName.get(row.getString('app'));
        const kind = row.getString('kind');
        const start = row.getInt('start');
        const since = scopeFor(app, kind);
        if (since && start >= since) {
            visible.push({ id: row.id, label: app.label, kind, start, end: row.getInt('end') });
            if (limit && visible.length >= limit) break;
        }
    }
    return { events: visible, updated: other.getInt('synced') };
}

exports.handle = (e, action) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const owner = e.auth.id;
    const now = Date.now();
    const input = e.requestInfo().body;
    let result;
    e.app.runInTransaction((tx) => {
        let record = profile(tx, owner);
        if (action === 'configure') record = configure(tx, record, owner, input, now);
        if (action === 'upload') {
            saveEvents(tx, record, owner, input, now);
            return;
        }
        result = { own: publicSettings(record), partner: partnerRows(tx, owner, space, now, action === 'preview' ? 2 : 0),
            serverTime: now };
    });
    e.response.header().set('Cache-Control', 'no-store');
    return action === 'upload' ? e.noContent(204) : e.json(200, result);
};

exports.prune = (app) => {
    app.db().delete(events, $dbx.exp('start < {:cutoff}', { cutoff: cutoff(Date.now()) })).execute();
};

exports.revoke = (e) => {
    const key = e.requestInfo().body.key;
    if (validKey(key)) {
        e.app.runInTransaction((tx) => {
            const hash = $security.sha256(key);
            const record = tx.findRecordsByFilter(profiles, 'revokeHash = {:hash}', '', 1, 0, { hash })[0];
            if (record) {
                configure(tx, record, record.getString('owner'),
                    { ...options(record), opens: false, duration: false }, Date.now());
            }
        });
    }
    return e.noContent(204);
};
