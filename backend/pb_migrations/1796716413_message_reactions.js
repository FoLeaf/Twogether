migrate((app) => {
    const messages = app.findCollectionByNameOrId('messages');
    messages.fields.add(new JSONField({ name: 'reactions', maxSize: 256 }));
    app.save(messages);
}, (app) => {
    const messages = app.findCollectionByNameOrId('messages');
    messages.fields.removeByName('reactions');
    app.save(messages);
});
