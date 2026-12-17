migrate((app) => {
    const album = app.findCollectionByNameOrId('album');
    album.fields.add(new NumberField({ name: 'motionScan', onlyInt: true, min: 0 }));
    album.fields.add(new JSONField({ name: 'motion', maxSize: 768 }));
    album.fields.add(new NumberField({ name: 'mediaRevision', onlyInt: true, min: 0 }));
    album.fields.add(new TextField({ name: 'contentKey', max: 64, pattern: '^[a-f0-9]{64}$' }));
    album.addIndex('idx_album_content', true, 'space,contentKey', "contentKey != ''");
    app.save(album);
}, (app) => {
    const count = new DynamicModel({n: 0});
    app.db().newQuery("SELECT count(*) AS n FROM album WHERE json_extract(motion,'$.video.id') IS NOT NULL").one(count);
    if (count.n) throw new Error('Keep motion references until all videos have been migrated.');
    const album = app.findCollectionByNameOrId('album');
    album.removeIndex('idx_album_content');
    for (const name of ['motion','mediaRevision','contentKey','motionScan']) album.fields.removeByName(name);
    app.save(album);
});
