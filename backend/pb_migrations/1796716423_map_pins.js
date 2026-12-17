migrate((app) => {
    const member = '@request.auth.collectionName = "members" && @request.auth.mustChange = false && @request.auth.space != ""';
    const scoped = member + ' && space = @request.auth.space';
    app.save(new Collection({
        name: 'map_pins', type: 'base', listRule: scoped, viewRule: scoped,
        createRule: member + ' && @request.body.space = @request.auth.space',
        updateRule: scoped + ' && @request.body.space:changed = false', deleteRule: scoped,
        fields: [
            { type: 'relation', name: 'space', collectionId: app.findCollectionByNameOrId('spaces').id,
                maxSelect: 1, required: true, cascadeDelete: true },
            { type: 'text', name: 'title', max: 100, required: true },
            { type: 'text', name: 'city', max: 100 },
            { type: 'text', name: 'address', max: 200 },
            { type: 'select', name: 'category', values: ['food', 'travel'], required: true, maxSelect: 1 },
            { type: 'number', name: 'latitude', min: -90, max: 90 },
            { type: 'number', name: 'longitude', min: -180, max: 180 },
            { type: 'text', name: 'day', max: 10, required: true },
            { type: 'number', name: 'rating', min: 0, max: 5, onlyInt: true },
            { type: 'text', name: 'notes', max: 2000 },
            { type: 'relation', name: 'photos', collectionId: app.findCollectionByNameOrId('album').id, maxSelect: 9 },
            { type: 'autodate', name: 'created', onCreate: true },
            { type: 'autodate', name: 'updated', onCreate: true },
        ],
        indexes: ['CREATE INDEX idx_pins_space_created ON map_pins (space, created, id)'],
    }));
}, (app) => app.delete(app.findCollectionByNameOrId('map_pins')));
