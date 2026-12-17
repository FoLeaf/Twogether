migrate((app) => {
    const rounds = new Collection({ type: 'base', name: 'question_rounds' });
    const members = app.findCollectionByNameOrId('members');
    const spaces = app.findCollectionByNameOrId('spaces');
    const relation = (name, collection) => new RelationField({ name, collectionId: collection.id, maxSelect: 1, required: true, cascadeDelete: true });
    rounds.fields.add(relation('space', spaces));
    rounds.fields.add(relation('initiator', members));
    rounds.fields.add(relation('recipient', members));
    rounds.fields.add(new TextField({ name: 'question', max: 200, required: true }));
    rounds.fields.add(new TextField({ name: 'first', max: 4000 }));
    rounds.fields.add(new TextField({ name: 'second', max: 4000 }));
    rounds.fields.add(new SelectField({ name: 'state', values: ['waiting', 'shared', 'hidden'], required: true, maxSelect: 1 }));
    rounds.fields.add(new AutodateField({ name: 'created', onCreate: true }));
    rounds.addIndex('idx_question_pending', true, 'space', "state = 'waiting'");
    rounds.addIndex('idx_question_history', false, 'space, state, created', '');
    app.save(rounds);
}, (app) => {
    app.delete(app.findCollectionByNameOrId('question_rounds'));
});
