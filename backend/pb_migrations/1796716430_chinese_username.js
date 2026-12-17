migrate(app => {
    const members = app.findCollectionByNameOrId('members');
    const field = members.fields.getByName('username');
    field.min = 2;
    field.pattern = '^([a-z0-9][a-z0-9_.-]{2,31}|[㐀-䶿一-鿿][a-z0-9㐀-䶿一-鿿_.-]{1,31}|[a-z0-9][a-z0-9_.-]*[㐀-䶿一-鿿][a-z0-9㐀-䶿一-鿿_.-]*)$';
    app.save(members);
}, app => {
    const members = app.findCollectionByNameOrId('members');
    if (app.findRecordsByFilter('members', "username != ''", '', 0, 0)
        .some(row => /[㐀-䶿一-鿿]/.test(row.getString('username')))) throw new Error('Chinese usernames in use');
    const field = members.fields.getByName('username');
    field.min = 3;
    field.pattern = '^[a-z0-9][a-z0-9_.-]*$';
    app.save(members);
});
