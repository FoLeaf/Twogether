migrate((app) => {
    const members = app.findCollectionByNameOrId('members');
    // Empty for legacy accounts and paired members. An admin-created orphan cannot pair.
    members.fields.add(new SelectField({ name: 'pairingStage', values: ['start', 'skipped'], maxSelect: 1 }));
    app.save(members);
    const member = name => ({
        name, type: 'relation', collectionId: members.id, maxSelect: 1, required: true, cascadeDelete: true,
    });
    app.save(new Collection({
        type: 'base', name: 'pair_requests',
        fields: [member('sender'), member('recipient'), { type: 'autodate', name: 'created', onCreate: true }],
        indexes: [
            'CREATE UNIQUE INDEX idx_pair_sender ON pair_requests (sender)',
            'CREATE INDEX idx_pair_recipient ON pair_requests (recipient)',
        ],
    }));
}, (app) => {
    app.delete(app.findCollectionByNameOrId('pair_requests'));
    const members = app.findCollectionByNameOrId('members');
    members.fields.removeByName('pairingStage');
    app.save(members);
});
