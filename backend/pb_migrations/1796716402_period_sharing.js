migrate((app) => {
    const profile = app.findCollectionByNameOrId('period_profiles');
    for (const name of ['sharing', 'autoStart', 'autoEnd']) profile.fields.add(new BoolField({ name }));
    profile.fields.add(new NumberField({ name: 'epoch', onlyInt: true }));
    app.save(profile);
    const messages = app.findCollectionByNameOrId('messages');
    const kind = messages.fields.getByName('kind');
    kind.values = [...kind.values, 'period'];
    messages.fields.add(new SelectField({
        name: 'periodState', values: ['shared', 'waiting', 'accepted', 'rejected', 'revoked'], maxSelect: 1,
    }));
    app.save(messages);
    const cards = new Collection({ type: 'base', name: 'period_cards' });
    cards.fields.add(new RelationField({ name: 'profile', collectionId: profile.id, maxSelect: 1, required: true, cascadeDelete: true }));
    cards.fields.add(new NumberField({ name: 'epoch', onlyInt: true }));
    cards.fields.add(new SelectField({
        name: 'kind', values: ['record', 'start', 'end', 'care', 'request', 'proposal'], maxSelect: 1, required: true,
    }));
    cards.fields.add(new JSONField({ name: 'payload', maxSize: 2048 }));
    cards.addIndex('idx_period_cards_profile', false, 'profile, epoch', '');
    app.save(cards);
}, (app) => {
    if (app.findRecordsByFilter('messages', 'kind = "period"', '', 1, 0).length) {
        throw new Error('Cannot remove period sharing while cards exist.');
    }
    app.delete(app.findCollectionByNameOrId('period_cards'));
    const messages = app.findCollectionByNameOrId('messages');
    const kind = messages.fields.getByName('kind');
    kind.values = kind.values.filter(value => value !== 'period');
    messages.fields.removeByName('periodState');
    app.save(messages);
    const profile = app.findCollectionByNameOrId('period_profiles');
    for (const name of ['sharing', 'autoStart', 'autoEnd', 'epoch']) profile.fields.removeByName(name);
    app.save(profile);
});
