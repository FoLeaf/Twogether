migrate((app) => {
    const profiles = app.findCollectionByNameOrId('period_profiles');
    profiles.fields.add(new BoolField({ name: 'calendarSharing' }));
    app.save(profiles);

    const space = app.findCollectionByNameOrId('spaces');
    const scoped = '@request.auth.collectionName = "members" && @request.auth.mustChange = false && @request.auth.space != "" && space = @request.auth.space';
    app.save(new Collection({
        name: 'shared_events', type: 'base', listRule: scoped, viewRule: scoped,
        fields: [
            { type: 'relation', name: 'space', collectionId: space.id, maxSelect: 1, required: true, cascadeDelete: true },
            { type: 'text', name: 'title', max: 80 },
            ...['startDay', 'endDay'].map(name => ({ type: 'text', name, max: 10 })),
            ...['startTime', 'endTime'].map(name => ({ type: 'text', name, max: 5 })),
            { type: 'text', name: 'zone', max: 80 },
            { type: 'text', name: 'place', max: 160 },
            { type: 'text', name: 'notes', max: 2000 },
            { type: 'number', name: 'revision', onlyInt: true, min: 1, required: true },
            { type: 'text', name: 'mutation', max: 15, hidden: true },
            { type: 'bool', name: 'deleted' },
            { type: 'autodate', name: 'created', onCreate: true },
            { type: 'autodate', name: 'updated', onCreate: true, onUpdate: true },
        ],
        indexes: ['CREATE INDEX idx_shared_events_space_created ON shared_events (space, created, id)'],
    }));
}, (app) => {
    app.delete(app.findCollectionByNameOrId('shared_events'));
    const profiles = app.findCollectionByNameOrId('period_profiles');
    profiles.fields.removeByName('calendarSharing');
    app.save(profiles);
});
