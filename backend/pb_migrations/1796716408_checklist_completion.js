migrate((app) => {
    const checklist = app.findCollectionByNameOrId('checklist');
    const media = app.findCollectionByNameOrId('album').fields.getByName('photo');
    checklist.fields.add(new TextField({ name: 'completionDay', max: 10, pattern: '^\\d{4}-\\d{2}-\\d{2}$' }));
    checklist.fields.add(new TextField({ name: 'completionPlace', max: 120 }));
    checklist.fields.add(new TextField({ name: 'completionNotes', max: 4000 }));
    checklist.fields.add(new BoolField({ name: 'completionKept' }));
    checklist.fields.add(new FileField({
        name: 'completionMedia', maxSelect: 1, maxSize: media.maxSize, mimeTypes: media.mimeTypes, protected: true,
    }));
    app.save(checklist);
}, (app) => {
    const list = app.findCollectionByNameOrId('checklist');
    for (const field of ['completionDay', 'completionPlace', 'completionNotes', 'completionKept', 'completionMedia']) {
        list.fields.removeByName(field);
    }
    app.save(list);
});
