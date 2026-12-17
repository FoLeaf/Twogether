migrate((app) => {
    const album = app.findCollectionByNameOrId('album');
    album.fields.add(new TextField({ name: 'city', max: 100 }));
    album.fields.add(new JSONField({ name: 'cityCenter', maxSize: 256 }));
    album.fields.add(new JSONField({ name: 'confirmedPoint', maxSize: 256 }));
    album.fields.add(new SelectField({ name: 'gpsSource', values: ['present', 'absent', 'hidden'], maxSelect: 1 }));
    app.save(album);
}, (app) => {
    const album = app.findCollectionByNameOrId('album');
    for (const field of ['city', 'cityCenter', 'confirmedPoint', 'gpsSource']) album.fields.removeByName(field);
    app.save(album);
});
