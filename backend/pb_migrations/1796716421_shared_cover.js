migrate((app) => {
    const spaces = app.findCollectionByNameOrId('spaces');
    const photos = app.findCollectionByNameOrId('journals').fields.getByName('photos');
    spaces.fields.add(new FileField({
        name: 'cover', maxSelect: 1, protected: true, maxSize: photos.maxSize, mimeTypes: photos.mimeTypes,
    }));
    app.save(spaces);
}, (app) => {
    const spaces = app.findCollectionByNameOrId('spaces');
    spaces.fields.removeByName('cover');
    app.save(spaces);
});
