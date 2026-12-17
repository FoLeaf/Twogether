migrate((app) => {
    const members = app.findCollectionByNameOrId('members');
    members.fields.getByName('email').required = false;
    members.fields.add(new TextField({ name: 'username', min: 3, max: 32, pattern: '^[a-z0-9][a-z0-9_.-]*$' }));
    members.addIndex('idx_members_username', true, 'username', "username != ''");
    members.passwordAuth = { enabled: true, identityFields: ['email', 'username'] };
    app.save(members);
}, (app) => {
    const members = app.findCollectionByNameOrId('members');
    members.passwordAuth = { enabled: true, identityFields: ['email'] };
    members.fields.getByName('email').required = true;
    members.removeIndex('idx_members_username');
    members.fields.removeByName('username');
    app.save(members);
});
