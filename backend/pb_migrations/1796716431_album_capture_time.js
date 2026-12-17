migrate(app => {
    const album = app.findCollectionByNameOrId('album');
    // EXIF DateTimeOriginal is local to the camera and may have no time zone.
    album.fields.add(new TextField({
        name: 'capturedAt', max: 19,
        pattern: '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}$',
    }));
    app.save(album);
}, app => {
    const album = app.findCollectionByNameOrId('album');
    album.fields.removeByName('capturedAt');
    app.save(album);
});
