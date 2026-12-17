migrate((app) => {
    const profiles = app.findCollectionByNameOrId('period_profiles');
    profiles.fields.add(new BoolField({ name: 'showOvulation' }));
    app.save(profiles);

    const notes = app.findCollectionByNameOrId('period_notes');
    notes.fields.add(new SelectField({ name: 'spotting', maxSelect: 1, values: ['有', '无'] }));
    app.save(notes);
}, (app) => {
    const notes = app.findCollectionByNameOrId('period_notes');
    if (app.findRecordsByFilter(notes, 'spotting != ""', '', 1, 0).length) {
        throw new Error('Cannot remove spotting while its records exist.');
    }
    notes.fields.removeByName('spotting');
    app.save(notes);

    const profiles = app.findCollectionByNameOrId('period_profiles');
    profiles.fields.removeByName('showOvulation');
    app.save(profiles);
});
