migrate((app) => {
    const messages = app.findCollectionByNameOrId('messages');
    messages.fields.add(new TextField({ name: 'desktopTarget', max: 24 }));
    app.save(messages);
    // Private queue. Only the sender's authenticated routes can read pending letters.
    app.save(new Collection({
        type: 'base', name: 'widget_letters',
        fields: [
            { type: 'relation', name: 'owner', collectionId: app.findCollectionByNameOrId('members').id,
                required: true, maxSelect: 1, cascadeDelete: true },
            { type: 'relation', name: 'space', collectionId: app.findCollectionByNameOrId('spaces').id,
                required: true, maxSelect: 1, cascadeDelete: true },
            { type: 'text', name: 'body', required: true, max: 240 },
            { type: 'text', name: 'desktopTarget', required: true, max: 24 },
            { type: 'number', name: 'due', required: true, onlyInt: true },
        ],
        indexes: ['CREATE INDEX idx_widget_letters_due ON widget_letters (due)'],
    }));
}, (app) => {
    app.delete(app.findCollectionByNameOrId('widget_letters'));
    const messages = app.findCollectionByNameOrId('messages');
    messages.fields.removeByName('desktopTarget');
    app.save(messages);
});
