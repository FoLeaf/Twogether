migrate((app) => {
    const profiles = app.findCollectionByNameOrId('usage_profiles');
    profiles.fields.getByName('settings').maxSize = 1_048_576;
    app.save(profiles);
}, (app) => {
    const profiles = app.findCollectionByNameOrId('usage_profiles');
    profiles.fields.getByName('settings').maxSize = 16_384;
    app.save(profiles);
});
