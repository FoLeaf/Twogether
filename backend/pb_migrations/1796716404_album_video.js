migrate((app) => {
    const album = app.findCollectionByNameOrId('album');
    const media = album.fields.getByName('photo');
    media.mimeTypes = [...media.mimeTypes, 'video/mp4', 'video/webm', 'video/quicktime', 'video/3gpp'];
    app.save(album);
}, (app) => {
    const album = app.findCollectionByNameOrId('album');
    if (app.findRecordsByFilter('album', 'photo ~ "%.mp4" || photo ~ "%.webm" || photo ~ "%.mov" || photo ~ "%.3gp"', '', 1, 0).length) {
        throw new Error('Cannot remove album video support while videos exist.');
    }
    const media = album.fields.getByName('photo');
    media.mimeTypes = media.mimeTypes.filter(type => !type.startsWith('video/'));
    app.save(album);
});
