migrate((app) => {
    const members = app.findCollectionByNameOrId('members');
    const visible = '@request.auth.collectionName = "members" && @request.auth.mustChange = false && ' +
        '(owner = @request.auth.id || (@request.auth.space != "" && owner.space = @request.auth.space))';
    const profiles = new Collection({
        name: 'portraits', type: 'base', listRule: visible, viewRule: visible,
        fields: [
            { type: 'relation', name: 'owner', collectionId: members.id, maxSelect: 1, required: true, cascadeDelete: true },
            { type: 'text', name: 'name', max: 40, required: true },
            { type: 'bool', name: 'bear' },
            { type: 'file', name: 'avatar', protected: true, maxSelect: 1, maxSize: 1048576, mimeTypes: ['image/jpeg'] },
            { type: 'autodate', name: 'created', onCreate: true },
            { type: 'autodate', name: 'updated', onCreate: true, onUpdate: true },
        ],
        indexes: ['CREATE UNIQUE INDEX idx_portraits_owner ON portraits (owner)'],
    });
    app.save(profiles);
    for (const member of app.findAllRecords('members')) {
        const row = new Record(profiles);
        row.id = member.id;
        row.set('owner', member.id);
        row.set('name', member.getString('displayName'));
        row.set('bear', member.getString('gender') === 'male');
        app.save(row);
        const gender = member.getString('gender');
        const mode = gender === 'male' ? 'care' : 'complete';
        if (gender && member.getString('periodMode') !== mode) {
            member.set('periodMode', mode);
            app.save(member);
        }
        if (gender === 'male') {
            for (const profile of app.findRecordsByFilter('period_profiles', 'owner = {:id}', '', 1, 0, { id: member.id })) {
                for (const key of ['sharing', 'autoStart', 'autoEnd', 'allowPerformance', 'calendarSharing']) profile.set(key, false);
                profile.set('disabled', true);
                profile.set('reminder', false);
                profile.set('epoch', profile.getInt('epoch') + 1);
                app.save(profile);
            }
        }
    }
    // Old clients could leave invitations and pending setups for the wrong account.
    for (const card of app.findAllRecords('period_cards')) {
        const kind = card.getString('kind');
        const message = app.findRecordById('messages', card.id);
        const sender = message.getString('owner');
        const invalid = kind === 'invite'
            ? app.findRecordsByFilter('members', 'space = {:space} && id != {:id} && gender = "male"', '', 1, 0,
                { space: message.getString('space'), id: sender }).length > 0
            : kind === 'setup'
                ? app.findRecordById('members', sender).getString('gender') === 'male'
                : card.getString('profile') && app.findRecordById('period_profiles', card.getString('profile')).getInt('epoch') !== card.getInt('epoch');
        if (invalid) {
            message.set('periodState', 'revoked');
            app.save(message);
            card.set('pendingFor', '');
            app.save(card);
        }
    }
    const notes = app.findCollectionByNameOrId('period_notes');
    notes.fields.getByName('spotting').values = ['有', '无', '点状', '少量', '较多'];
    app.save(notes);
    for (const [name, field] of [['album', 'photo'], ['journals', 'photos']]) {
        const collection = app.findCollectionByNameOrId(name);
        collection.fields.getByName(field).maxSize = 64 * 1024 * 1024;
        app.save(collection);
    }
}, (app) => {
    if (app.findRecordsByFilter('portraits', 'avatar != ""', '', 1, 0).length ||
        app.findRecordsByFilter('period_notes', 'spotting != "" && spotting != "有" && spotting != "无"', '', 1, 0).length) {
        throw new Error('Export new avatars and spotting records before rollback.');
    }
    app.delete(app.findCollectionByNameOrId('portraits'));
    const notes = app.findCollectionByNameOrId('period_notes');
    notes.fields.getByName('spotting').values = ['有', '无'];
    app.save(notes);
    for (const [name, field] of [['album', 'photo'], ['journals', 'photos']]) {
        const collection = app.findCollectionByNameOrId(name);
        collection.fields.getByName(field).maxSize = 20 * 1024 * 1024;
        app.save(collection);
    }
});
