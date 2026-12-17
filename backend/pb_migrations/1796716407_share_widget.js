migrate((app) => {
    const messages = app.findCollectionByNameOrId('messages');
    messages.fields.add(new BoolField({ name: 'desktopPhoto' }));
    app.save(messages);
}, (app) => {
    const messages = app.findCollectionByNameOrId('messages');
    messages.fields.removeByName('desktopPhoto');
    app.save(messages);
});
