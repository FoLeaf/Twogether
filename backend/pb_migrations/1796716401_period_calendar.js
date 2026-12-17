migrate((app) => {
    const members = app.findCollectionByNameOrId('members');
    const owner = () => new RelationField({ name: 'owner', collectionId: members.id, maxSelect: 1, required: true, cascadeDelete: true });
    const day = (name, required) => new TextField({ name, required, max: 10, pattern: '^\\d{4}-\\d{2}-\\d{2}$' });
    const text = (name) => new TextField({ name, max: 80 });
    const profile = new Collection({ type: 'base', name: 'period_profiles' });
    profile.fields.add(owner());
    profile.fields.add(new NumberField({ name: 'cycle', required: true, onlyInt: true, min: 1, max: 366 }));
    profile.fields.add(new NumberField({ name: 'duration', required: true, onlyInt: true, min: 1, max: 366 }));
    profile.fields.add(new BoolField({ name: 'reminder' }));
    profile.addIndex('idx_period_profiles_owner', true, 'owner', '');
    app.save(profile);
    const entries = new Collection({ type: 'base', name: 'period_entries' });
    entries.fields.add(owner());
    entries.fields.add(day('start', true));
    entries.fields.add(day('end', false));
    entries.addIndex('idx_period_entries_start', true, 'owner, start', '');
    app.save(entries);
    const notes = new Collection({ type: 'base', name: 'period_notes' });
    notes.fields.add(owner());
    notes.fields.add(day('day', true));
    for (const name of ['flow', 'pain', 'mood']) notes.fields.add(text(name));
    notes.addIndex('idx_period_notes_day', true, 'owner, day', '');
    app.save(notes);
}, (app) => {
    for (const name of ['period_notes', 'period_entries', 'period_profiles']) {
        app.delete(app.findCollectionByNameOrId(name));
    }
});
