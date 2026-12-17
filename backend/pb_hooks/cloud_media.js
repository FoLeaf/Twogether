const fields = { album: 'photo', messages: 'media', journals: 'photos', checklist: 'completionMedia', spaces: 'cover' };
const idPattern = /^[0-9a-f]{32}$/;
function refs(record) {
    const raw = record.getString('cloudMedia');
    const items = raw && raw !== 'null' ? JSON.parse(raw) : [];
    if (!Array.isArray(items)) throw new BadRequestError('Invalid cloud attachments.');
    return items;
}
exports.refs = refs;

function motionOf(row) {
    const value = row.getString('motion');
    return value ? JSON.parse(value) : null;
}

exports.validate = (e, record = e.record, revision = false) => {
    const kind = record.collection().name;
    const field = fields[kind];
    const count = record.getStringSlice(field).length;
    const list = refs(record);
    if (kind === 'album' && !count && !record.getUnsavedFiles(field).length && !list.length)
        throw new BadRequestError('Choose a photo or video.');
    if (list.length + count > (kind === 'journals' ? 6 : 1))
        throw new BadRequestError('Too many attachments.');
    const live = kind === 'album' && motionOf(record);
    if (kind === 'album' && !revision && (record.getInt('mediaRevision') !== 0 || record.getInt('motionScan') !== 0))
        throw new BadRequestError('Invalid revision.');
    if (live && (!list.length || !record.getString('contentKey')))
        throw new BadRequestError('Missing motion photo.');
    if (!list.length) return;
    const old = refs(record.original());
    const seen = new Set();
    const objects = {};
    for (const ref of list) {
        if (!ref || typeof ref !== 'object' || Object.keys(ref).some(k => !['id','ext','preview','tile'].includes(k)))
            throw new BadRequestError('Invalid reference.');
        const image = /^(jpg|jpeg|png|gif|webp|avif|heic|heif)$/.test(ref.ext);
        const video = /^(mp4|mov|3gp|webm)$/.test(ref.ext);
        const audio = ref.ext === 'm4a';
        if (typeof ref.ext !== 'string' || !(image || (video && ['album','checklist'].includes(kind)) ||
            (audio && kind === 'messages' && record.getString('kind') === 'voice')))
            throw new BadRequestError('Invalid file type.');
        if (kind === 'messages' && (record.getString('kind') === 'voice') !== audio)
            throw new BadRequestError('Invalid message attachment.');
        const variants = image ? ['id','tile','preview'] : video ? ['id','tile'] : ['id'];
        if (Object.keys(ref).length !== variants.length + 1) throw new BadRequestError('Missing media variant.');
        const retained = kind !== 'album' && old.some(previous => variants.every(k => previous[k] === ref[k]) && previous.ext === ref.ext);
        for (const part of variants) {
            const id = ref[part];
            if (typeof id !== 'string' || !idPattern.test(id) || seen.has(id)) throw new BadRequestError('Invalid media id.');
            seen.add(id);
            if (!retained) objects[id] = part === 'id' && !image ? (video ? 'video' : 'audio') : 'image';
        }
    }
    if (live) {
        const v = live.video;
        if (live.v !== 1 || !['embedded','pair'].includes(live.source) ||
            !Number.isSafeInteger(live.durationMs) || live.durationMs < 1 || typeof live.hasAudio !== 'boolean' ||
            Object.keys(live).some(k => !['v','source','video','hasAudio','durationMs'].includes(k)) ||
            !v || Object.keys(v).length !== 2 || !['mov','mp4'].includes(v.ext) ||
            typeof v.id !== 'string' || !idPattern.test(v.id) || seen.has(v.id) || !list[0].preview)
            throw new BadRequestError('Invalid motion photo.');
        objects[v.id] = 'video';
    }
    if (!Object.keys(objects).length) return;
    const space = require(__hooks + '/records.js').requireMember(e);
    if (!record.id || (kind === 'spaces' ? record.id : record.getString('space')) !== space) throw new ForbiddenError();
    const key = $os.getenv('MEDIA_BRIDGE_KEY');
    const origin = $os.getenv('MEDIA_BRIDGE_ORIGIN') || 'http://127.0.0.1:18092';
    if (key.length < 32 || !/^http:\/\/127\.0\.0\.1:[0-9]+$/.test(origin)) throw new ApiError(503, 'Storage unavailable.');
    const response = $http.send({
        method: 'POST', url: origin + '/internal/media/validate', timeout: 5,
        headers: { 'X-Media-Bridge': key, 'Content-Type':'application/json' },
        body: JSON.stringify({ owner:e.auth.id, space, binding:kind+'/'+record.id, objects }),
    });
    if (response.statusCode !== 200 || response.json.valid !== true) throw new BadRequestError('Media unavailable.');
    if (kind === 'album') {
        const sizes = response.json.sizes || {};
        const ref = list[0];
        const size = sizes[ref.id];
        const total = size + (live && live.source === 'pair' ? sizes[live.video.id] : 0);
        if (!Number.isSafeInteger(total) || size <= 0 ||
            total > (live ? 128 : ref.preview ? 64 : 20) * 1048576 ||
            (live && !(sizes[live.video.id] > 0))) throw new BadRequestError('Invalid album size.');
    }
};

exports.linked = (e) => {
    const key = $os.getenv('MEDIA_BRIDGE_KEY');
    if (key.length < 32 || e.request.header.get('X-Media-Bridge') !== key) throw new NotFoundError();
    const input = e.requestInfo().body;
    const match = /^(messages|album|journals|checklist|spaces)\/([a-z0-9]{15})$/.exec(input.binding);
    if (!match || !idPattern.test(input.object)) throw new BadRequestError();
    const row = e.app.findRecordsByFilter(match[1], 'id = {:id}', '', 1, 0, {id:match[2]})[0];
    const linked = Boolean(row && (match[1] === 'spaces' ? row.id : row.getString('space')) === input.space &&
        !(match[1] === 'messages' && row.getBool('recalled')) &&
        (refs(row).some(ref => [ref.id,ref.tile,ref.preview].includes(input.object)) ||
         (match[1] === 'album' && motionOf(row)?.video?.id === input.object)));
    return e.json(200,{linked});
};
