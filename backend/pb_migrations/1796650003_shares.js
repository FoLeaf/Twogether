migrate((app) => {
    const messages = app.findCollectionByNameOrId('messages');
    const members = app.findCollectionByNameOrId('members');
    const kind = messages.fields.getByName('kind');
    kind.values = [...kind.values, 'share'];
    messages.fields.add(new RelationField({ name: 'keptBy', collectionId: members.id, maxSelect: 1 }));
    messages.fields.add(new DateField({ name: 'keptAt' }));
    app.save(messages);
}, (app) => {
    const messages = app.findCollectionByNameOrId('messages');
    if (app.findRecordsByFilter('messages', 'kind = "share"', '', 1, 0).length) {
        throw new Error('Cannot remove sharing fields while shares exist.');
    }
    const kind = messages.fields.getByName('kind');
    kind.values = kind.values.filter(value => value !== 'share');
    messages.fields.removeByName('keptBy');
    messages.fields.removeByName('keptAt');
    app.save(messages);
});
