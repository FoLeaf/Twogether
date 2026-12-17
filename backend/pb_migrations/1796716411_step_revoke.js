migrate((app) => {
    const steps = app.findCollectionByNameOrId('daily_steps');
    steps.fields.add(new TextField({ name: 'revokeHash', max: 64 }));
    steps.addIndex('idx_step_revoke', true, 'revokeHash', "revokeHash != ''");
    app.save(steps);
}, (app) => {
    const steps = app.findCollectionByNameOrId('daily_steps');
    steps.removeIndex('idx_step_revoke');
    steps.fields.removeByName('revokeHash');
    app.save(steps);
});
