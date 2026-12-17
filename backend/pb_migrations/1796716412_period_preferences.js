migrate((app) => {
    const members = app.findCollectionByNameOrId('members');
    members.fields.add(new SelectField({ name: 'gender', values: ['female', 'male'], maxSelect: 1 }));
    members.fields.add(new SelectField({ name: 'periodMode', values: ['complete', 'care'], maxSelect: 1 }));
    app.save(members);
}, (app) => {
    const members = app.findCollectionByNameOrId('members');
    members.fields.removeByName('gender');
    members.fields.removeByName('periodMode');
    app.save(members);
});
