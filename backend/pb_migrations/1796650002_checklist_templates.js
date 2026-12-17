migrate((app) => {
    const checklist = app.findCollectionByNameOrId('checklist');
    checklist.fields.add(new TextField({ name: 'template', max: 24, pattern: '^[a-z]+-[0-9]{2}$' }));
    checklist.updateRule += ' && @request.body.template:isset = false';
    checklist.addIndex('idx_checklist_template', true, 'space, template', "template != ''");
    app.save(checklist);
}, (app) => {
    const checklist = app.findCollectionByNameOrId('checklist');
    checklist.removeIndex('idx_checklist_template');
    checklist.fields.removeByName('template');
    checklist.updateRule = checklist.updateRule.replace(' && @request.body.template:isset = false', '');
    app.save(checklist);
});
