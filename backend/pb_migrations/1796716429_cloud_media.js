migrate((app) => {
    for (const name of ['messages', 'album', 'journals', 'checklist', 'spaces']) {
        const collection = app.findCollectionByNameOrId(name);
        collection.fields.add(new JSONField({ name: 'cloudMedia', maxSize: 4096 }));
        if (name === 'album') collection.fields.getByName('photo').required = false;
        app.save(collection);
    }
}, (app) => {
    for (const name of ['messages', 'album', 'journals', 'checklist', 'spaces']) {
        const count = new DynamicModel({ n: 0 });
        app.db().newQuery("SELECT count(*) AS n FROM " + name + " WHERE json_array_length(cloudMedia)>0").one(count);
        if (count.n > 0) throw new Error('Migrate cloud attachments before rollback.');
        const collection = app.findCollectionByNameOrId(name);
        collection.fields.removeByName('cloudMedia');
        if (name === 'album') collection.fields.getByName('photo').required = true;
        app.save(collection);
    }
});
