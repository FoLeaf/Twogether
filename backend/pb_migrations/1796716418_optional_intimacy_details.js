migrate((app) => {
    const intimacy = app.findCollectionByNameOrId('period_intimacy');
    intimacy.fields.add(new BoolField({ name: 'hasHour' }));
    intimacy.fields.getByName('measure').required = false;
    app.save(intimacy);
    app.db().newQuery('UPDATE period_intimacy SET hasHour = TRUE').execute();
}, (app) => {
    const intimacy = app.findCollectionByNameOrId('period_intimacy');
    if (app.findRecordsByFilter(intimacy, 'hasHour = false || measure = ""', '', 1, 0).length) {
        throw new Error('Cannot require intimacy details while records have missing values.');
    }
    intimacy.fields.getByName('measure').required = true;
    intimacy.fields.removeByName('hasHour');
    app.save(intimacy);
});
