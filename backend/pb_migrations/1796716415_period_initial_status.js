migrate((app) => {
    const entries = app.findCollectionByNameOrId('period_entries');
    entries.fields.add(new BoolField({ name: 'endUnknown' }));
    return app.save(entries);
}, (app) => {
    const entries = app.findCollectionByNameOrId('period_entries');
    entries.fields.removeByName('endUnknown');
    return app.save(entries);
});
