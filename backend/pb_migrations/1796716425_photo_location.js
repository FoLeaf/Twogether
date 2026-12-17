migrate((app) => {
    const album = app.findCollectionByNameOrId('album');
    album.fields.add(new JSONField({ name: 'photoPoint', maxSize: 256 }));
    app.save(album);
}, (app) => {
    const album = app.findCollectionByNameOrId('album');
    album.fields.removeByName('photoPoint');
    app.save(album);
});
