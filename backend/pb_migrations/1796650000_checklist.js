migrate((app) => {
    const space = app.findCollectionByNameOrId('spaces');
    const active = '@request.auth.collectionName = "members" && @request.auth.space != "" && @request.auth.mustChange = false';
    const scoped = active + ' && space = @request.auth.space';
    app.save(new Collection({
        name: 'checklist', type: 'base',
        listRule: scoped, viewRule: scoped, deleteRule: scoped,
        createRule: active + ' && @request.body.space = @request.auth.space',
        updateRule: scoped + ' && @request.body.space:isset = false',
        fields: [
            { type: 'relation', name: 'space', collectionId: space.id, maxSelect: 1, required: true },
            { type: 'text', name: 'title', required: true },
            { type: 'bool', name: 'completed' },
            { type: 'autodate', name: 'created', onCreate: true },
            { type: 'autodate', name: 'updated', onCreate: true, onUpdate: true },
        ],
        indexes: ['CREATE INDEX idx_checklist_space_created ON checklist (space, created, id)'],
    }));
}, (app) => app.delete(app.findCollectionByNameOrId('checklist')));
