migrate((app) => {
    const text = (name, max, required = false, pattern = '') => ({ type: 'text', name, max, required, pattern });
    const relation = (name, collection, required = true) => ({
        type: 'relation', name, collectionId: collection.id, maxSelect: 1, required,
    });
    const select = (name, values) => ({ type: 'select', name, values, maxSelect: 1, required: true });
    const bool = (name) => ({ type: 'bool', name });
    const date = (name, required = true) => text(name, 10, required, '^\\d{4}-\\d{2}-\\d{2}$');
    const imageTypes = ['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/heic', 'image/heif', 'image/avif'];
    const file = (name, mimeTypes, maxSelect, required = false) => ({
        type: 'file', name, protected: true, maxSize: 20971520, mimeTypes, maxSelect, required,
    });
    const audit = [
        { type: 'autodate', name: 'created', onCreate: true },
        { type: 'autodate', name: 'updated', onCreate: true, onUpdate: true },
    ];
    const active = '@request.auth.collectionName = "members" && @request.auth.id != "" && @request.auth.space != "" && @request.auth.mustChange = false';
    const inSpace = `${active} && space = @request.auth.space`;
    const creating = `${active} && @request.body.space = @request.auth.space`;
    const owner = `${inSpace} && owner = @request.auth.id`;
    const creatingOwned = `${creating} && @request.body.owner = @request.auth.id`;
    const updatingOwned = `${owner} && @request.body.owner:isset = false && @request.body.space:isset = false`;
    const create = (definition) => {
        const collection = new Collection(definition);
        app.save(collection);
        return collection;
    };

    const spaces = create({
        name: 'spaces', type: 'base', fields: [date('started', false), ...audit],
    });
    const members = create({
        name: 'members', type: 'auth', fields: [relation('space', spaces, false), bool('mustChange'), text('displayName', 40, true)],
        authRule: '', passwordAuth: { enabled: true, identityFields: ['email'] },
    });
    spaces.listRule = `${active} && id = @request.auth.space`;
    spaces.viewRule = spaces.listRule;
    spaces.updateRule = spaces.listRule;
    app.save(spaces);
    const scopedFields = [relation('space', spaces), ...audit];
    const ownerField = relation('owner', members);
    const messages = create({
        name: 'messages', type: 'base', listRule: inSpace, viewRule: inSpace, createRule: creatingOwned,
        fields: [...scopedFields, ownerField, select('kind', ['text', 'image', 'voice']), text('body', 8000),
            file('media', [...imageTypes, 'audio/mp4', 'audio/x-m4a', 'video/mp4'], 1), bool('recalled')],
        indexes: ['CREATE INDEX idx_couple_message_updated ON messages (space, updated, id)',
            'CREATE INDEX idx_couple_message_created ON messages (space, created, id)'],
    });
    messages.fields.add(new RelationField(relation('reply', messages, false)));
    app.save(messages);

    create({ name: 'receipts', type: 'base', listRule: inSpace, viewRule: inSpace, fields: [...scopedFields, ownerField,
        relation('message', messages), text('cursor', 48, true)],
        indexes: ['CREATE UNIQUE INDEX idx_couple_receipt_owner ON receipts (owner)'],
    });
    create({ name: 'journals', type: 'base', listRule: inSpace, viewRule: inSpace, createRule: creatingOwned,
        updateRule: updatingOwned, deleteRule: owner,
        fields: [...scopedFields, ownerField, text('body', 20000), file('photos', imageTypes, 6)],
    });
    create({ name: 'album', type: 'base', listRule: inSpace, viewRule: inSpace, createRule: creatingOwned, deleteRule: owner,
        fields: [...scopedFields, ownerField, file('photo', imageTypes, 1, true)],
    });
    create({ name: 'dates', type: 'base', listRule: inSpace, viewRule: inSpace, createRule: creating,
        updateRule: `${inSpace} && @request.body.space:isset = false`, deleteRule: inSpace,
        fields: [...scopedFields, text('title', 80, true), select('kind', ['anniversary', 'birthday']), date('day')],
    });
}, (app) => {
    for (const name of ['dates', 'album', 'journals', 'receipts', 'messages', 'members', 'spaces']) {
        app.delete(app.findCollectionByNameOrId(name));
    }
});
