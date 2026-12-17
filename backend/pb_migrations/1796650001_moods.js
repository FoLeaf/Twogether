migrate((app) => {
    const space = app.findCollectionByNameOrId('spaces');
    const members = app.findCollectionByNameOrId('members');
    const current = '@request.auth.collectionName = "members" && @request.auth.space != "" && @request.auth.mustChange = false && space = @request.auth.space && expires > @now';
    app.save(new Collection({
        name: 'moods', type: 'base', listRule: current, viewRule: current,
        fields: [
            { type: 'relation', name: 'space', collectionId: space.id, maxSelect: 1, required: true },
            { type: 'relation', name: 'owner', collectionId: members.id, maxSelect: 1, required: true },
            { type: 'select', name: 'mood', values: ['happy', 'calm', 'miss', 'tired', 'anxious', 'sad'], maxSelect: 1, required: true },
            { type: 'text', name: 'status', max: 60 },
            { type: 'text', name: 'day', required: true, max: 10 },
            { type: 'date', name: 'expires', required: true },
            { type: 'autodate', name: 'created', onCreate: true },
            { type: 'autodate', name: 'updated', onCreate: true, onUpdate: true },
        ],
        indexes: ['CREATE UNIQUE INDEX idx_mood_owner ON moods (owner)'],
    }));
}, (app) => app.delete(app.findCollectionByNameOrId('moods')));
