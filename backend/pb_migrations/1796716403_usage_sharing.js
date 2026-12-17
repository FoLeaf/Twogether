migrate((app) => {
    const members = app.findCollectionByNameOrId('members');
    const owner = () => new RelationField({ name: 'owner', collectionId: members.id, maxSelect: 1, required: true, cascadeDelete: true });
    const millis = (name) => new NumberField({ name, onlyInt: true });
    const profile = new Collection({ type: 'base', name: 'usage_profiles' });
    profile.fields.add(owner());
    profile.fields.add(new JSONField({ name: 'settings', maxSize: 16384 }));
    profile.fields.add(millis('version'));
    profile.fields.add(millis('synced'));
    profile.addIndex('idx_usage_profile_owner', true, 'owner', '');
    app.save(profile);
    const events = new Collection({ type: 'base', name: 'usage_events' });
    events.fields.add(owner());
    events.fields.add(new TextField({ name: 'app', max: 180, required: true }));
    events.fields.add(new SelectField({ name: 'kind', values: ['open', 'duration'], required: true, maxSelect: 1 }));
    events.fields.add(millis('start'));
    events.fields.add(millis('end'));
    events.addIndex('idx_usage_event_key', true, 'owner, app, kind, start', '');
    events.addIndex('idx_usage_event_date', false, 'owner, start', '');
    app.save(events);
}, (app) => {
    app.delete(app.findCollectionByNameOrId('usage_events'));
    app.delete(app.findCollectionByNameOrId('usage_profiles'));
});
