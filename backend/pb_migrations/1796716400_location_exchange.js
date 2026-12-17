migrate((app) => {
    const messages = app.findCollectionByNameOrId('messages');
    const kind = messages.fields.getByName('kind');
    kind.values = [...kind.values, 'location_exchange'];
    messages.fields.add(new SelectField({
        name: 'locationState', values: ['waiting', 'unlocked', 'withdrawn', 'expired'], maxSelect: 1,
    }));
    app.save(messages);
    const exchanges = new Collection({ type: 'base', name: 'exchange_points' });
    exchanges.fields.add(new NumberField({ name: 'expires', required: true, onlyInt: true }));
    exchanges.fields.add(new JSONField({ name: 'first', required: true, maxSize: 512 }));
    exchanges.fields.add(new JSONField({ name: 'second', maxSize: 512 }));
    exchanges.addIndex('idx_exchange_expires', false, 'expires', '');
    app.save(exchanges);
}, (app) => {
    if (app.findRecordsByFilter('messages', 'kind = "location_exchange"', '', 1, 0).length) {
        throw new Error('Cannot remove location exchange while cards exist.');
    }
    app.delete(app.findCollectionByNameOrId('exchange_points'));
    const messages = app.findCollectionByNameOrId('messages');
    const kind = messages.fields.getByName('kind');
    kind.values = kind.values.filter(value => value !== 'location_exchange');
    messages.fields.removeByName('locationState');
    app.save(messages);
});
