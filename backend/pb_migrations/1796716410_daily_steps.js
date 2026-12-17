migrate((app) => {
    const steps = new Collection({ type: 'base', name: 'daily_steps' });
    const member = app.findCollectionByNameOrId('members');
    steps.fields.add(new RelationField({ name: 'owner', collectionId: member.id, maxSelect: 1, required: true, cascadeDelete: true }));
    for (const name of ['goal', 'count', 'version', 'synced']) steps.fields.add(new NumberField({ name, onlyInt: true }));
    for (const name of ['available', 'sharing']) steps.fields.add(new BoolField({ name }));
    steps.fields.add(new TextField({ name: 'day', max: 10 }));
    steps.addIndex('idx_daily_steps_owner', true, 'owner', '');
    app.save(steps);
}, (app) => {
    app.delete(app.findCollectionByNameOrId('daily_steps'));
});
