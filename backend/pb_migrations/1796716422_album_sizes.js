const albumSizes = ['480x480f', '1280x1280f'];
migrate((app) => {
    const album = app.findCollectionByNameOrId('album');
    const field = album.fields.getByName('photo');
    field.thumbs = [...new Set([...field.thumbs, ...albumSizes])];
    app.save(album);
}, (app) => {
    const album = app.findCollectionByNameOrId('album');
    const field = album.fields.getByName('photo');
    field.thumbs = field.thumbs.filter(size => !albumSizes.includes(size));
    app.save(album);
});
