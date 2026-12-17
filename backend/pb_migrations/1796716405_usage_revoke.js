migrate((app) => {
    const config = app.findCollectionByNameOrId('usage_profiles');
    config.fields.add(new TextField({ name: 'revokeHash', max: 64 }));
    config.addIndex('idx_usage_revoke', true, 'revokeHash', "revokeHash != ''");
    app.save(config);
}, (app) => {
    const config = app.findCollectionByNameOrId('usage_profiles');
    config.removeIndex('idx_usage_revoke');
    config.fields.removeByName('revokeHash');
    app.save(config);
});
