migrate(app => {
    const profiles = app.findCollectionByNameOrId('period_profiles');
    profiles.fields.add(new BoolField({ name: 'useHistory' }));
    app.save(profiles);
}, app => {
    const profiles = app.findCollectionByNameOrId('period_profiles');
    profiles.fields.removeByName('useHistory');
    app.save(profiles);
});
