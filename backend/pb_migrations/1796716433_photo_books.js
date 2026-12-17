migrate(app => {
    const journals = app.findCollectionByNameOrId('journals');
    journals.fields.add(new TextField({name: 'day', max: 10, pattern: '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'}));
    journals.fields.add(new TextField({name: 'place', max: 80}));
    app.save(journals);

    const member = '@request.auth.collectionName = "members" && @request.auth.mustChange = false && @request.auth.space != ""';
    const scope = member + ' && space = @request.auth.space && (favorite = false || owner = @request.auth.id)';
    const relation = (name, target, maxSelect = 1) => ({
        type: 'relation', name, collectionId: app.findCollectionByNameOrId(target).id, maxSelect,
        required: maxSelect === 1, cascadeDelete: maxSelect === 1,
    });
    app.save(new Collection({
        name: 'photo_books', type: 'base', listRule: scope, viewRule: scope,
        createRule: member + ' && @request.body.space = @request.auth.space && @request.body.owner = @request.auth.id',
        updateRule: scope + ' && @request.body.space:isset = false && @request.body.owner:isset = false && @request.body.favorite:isset = false && (owner = @request.auth.id || @request.body.name:isset = false)',
        deleteRule: scope + ' && owner = @request.auth.id',
        fields: [
            relation('space', 'spaces'), relation('owner', 'members'), relation('photos', 'album', 10000),
            { type: 'text', name: 'name', max: 80, required: true },
            { type: 'bool', name: 'favorite' },
            { type: 'autodate', name: 'created', onCreate: true },
            { type: 'autodate', name: 'updated', onCreate: true, onUpdate: true },
        ],
        indexes: [
            'CREATE UNIQUE INDEX idx_photo_book_title ON photo_books (space, name) WHERE favorite = 0',
            'CREATE UNIQUE INDEX idx_favorites ON photo_books (space, owner) WHERE favorite = 1',
        ],
    }));
}, app => {
    const books = app.findCollectionByNameOrId('photo_books');
    if (app.countRecords(books) || app.countRecords('journals', $dbx.exp("day != '' OR place != ''"))) {
        throw new Error('Export photo books and journal dates before rolling back.');
    }
    app.delete(books);
    const journals = app.findCollectionByNameOrId('journals');
    journals.fields.removeByName('day');
    journals.fields.removeByName('place');
    app.save(journals);
});
