migrate((app) => {
    const profiles = app.findCollectionByNameOrId('period_profiles');
    for (const name of ['disabled', 'showIntimacy', 'allowPerformance', 'seenGuide']) {
        profiles.fields.add(new BoolField({ name }));
    }
    for (const name of ['ownerPromptDay', 'partnerPromptDay', 'performanceDay']) {
        profiles.fields.add(new TextField({ name, max: 10 }));
    }
    app.save(profiles);
    app.db().newQuery('UPDATE period_profiles SET seenGuide = TRUE, showIntimacy = TRUE').execute();
    app.db().newQuery("UPDATE period_entries AS entry SET endUnknown = TRUE WHERE end = '' AND EXISTS (SELECT 1 FROM period_entries AS later WHERE later.owner = entry.owner AND later.start > entry.start)").execute();
    const notes = app.findCollectionByNameOrId('period_notes');
    notes.fields.add(new TextField({ name: 'performance', max: 80 }));
    app.save(notes);

    const messages = app.findCollectionByNameOrId('messages');
    const state = messages.fields.getByName('periodState');
    state.values = [...state.values, 'submitted'];
    app.save(messages);

    const cards = app.findCollectionByNameOrId('period_cards');
    cards.fields.getByName('profile').required = false;
    const kind = cards.fields.getByName('kind');
    kind.values = [...kind.values, 'opened', 'intimacy', 'invite', 'setup', 'performance', 'selfReport', 'quiz', 'painProposal'];
    cards.fields.add(new TextField({ name: 'pendingFor', max: 15 }));
    cards.fields.add(new TextField({ name: 'space', max: 15 }));
    cards.fields.add(new AutodateField({ name: 'created', onCreate: true }));
    cards.addIndex('idx_period_cards_pending', false, 'pendingFor, space, created', '');
    app.save(cards);

    const intimacy = new Collection({ type: 'base', name: 'period_intimacy' });
    const members = app.findCollectionByNameOrId('members');
    intimacy.fields.add(new RelationField({ name: 'owner', collectionId: members.id, maxSelect: 1, required: true, cascadeDelete: true }));
    intimacy.fields.add(new TextField({ name: 'day', required: true, max: 10 }));
    intimacy.fields.add(new NumberField({ name: 'hour', min: 0, max: 23, onlyInt: true }));
    intimacy.fields.add(new NumberField({ name: 'count', required: true, min: 1, max: 99, onlyInt: true }));
    intimacy.fields.add(new SelectField({
        name: 'measure', required: true, maxSelect: 1,
        values: ['none', 'condom', 'pill', 'emergency', 'withdrawal', 'other'],
    }));
    intimacy.addIndex('idx_period_intimacy_day', false, 'owner, day', '');
    app.save(intimacy);

    const feedback = new Collection({ type: 'base', name: 'period_feedback' });
    const active = '@request.auth.collectionName = "members" && @request.auth.space != "" && @request.auth.mustChange = false';
    feedback.createRule = active + ' && @request.body.owner = @request.auth.id';
    feedback.viewRule = active + ' && owner = @request.auth.id';
    feedback.fields.add(new RelationField({ name: 'owner', collectionId: members.id, maxSelect: 1, required: true, cascadeDelete: true }));
    feedback.fields.add(new SelectField({ name: 'category', values: ['bug', 'suggestion', 'other'], required: true, maxSelect: 1 }));
    feedback.fields.add(new TextField({ name: 'body', required: true, max: 200 }));
    feedback.fields.add(new TextField({ name: 'contact', max: 100 }));
    feedback.fields.add(new FileField({ name: 'image', maxSelect: 1, protected: true, maxSize: 5242880,
        mimeTypes: ['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/heic', 'image/heif', 'image/avif'] }));
    feedback.fields.add(new AutodateField({ name: 'created', onCreate: true }));
    app.save(feedback);
}, (app) => {
    const newKinds = ['opened', 'intimacy', 'invite', 'setup', 'performance', 'selfReport', 'quiz', 'painProposal'];
    const cards = app.findCollectionByNameOrId('period_cards');
    if (newKinds.some(kind => app.findRecordsByFilter(cards, 'kind = {:kind}', '', 1, 0, { kind }).length)) {
        throw new Error('Cannot remove the period assistant while its cards exist.');
    }
    const intimacy = app.findCollectionByNameOrId('period_intimacy');
    if (app.findRecordsByFilter(intimacy, '', '', 1, 0).length) throw new Error('Intimacy records exist.');
    const feedback = app.findCollectionByNameOrId('period_feedback');
    if (app.findRecordsByFilter(feedback, '', '', 1, 0).length) throw new Error('Period feedback exists.');
    app.delete(feedback);
    app.delete(intimacy);
    cards.fields.getByName('profile').required = true;
    const kind = cards.fields.getByName('kind');
    kind.values = kind.values.filter(value => !newKinds.includes(value));
    cards.removeIndex('idx_period_cards_pending');
    cards.fields.removeByName('pendingFor');
    cards.fields.removeByName('space');
    cards.fields.removeByName('created');
    app.save(cards);
    const messages = app.findCollectionByNameOrId('messages');
    const state = messages.fields.getByName('periodState');
    state.values = state.values.filter(value => value !== 'submitted');
    app.save(messages);
    const notes = app.findCollectionByNameOrId('period_notes');
    notes.fields.removeByName('performance');
    app.save(notes);
    const profiles = app.findCollectionByNameOrId('period_profiles');
    for (const name of ['disabled', 'showIntimacy', 'allowPerformance', 'seenGuide', 'ownerPromptDay', 'partnerPromptDay', 'performanceDay']) {
        profiles.fields.removeByName(name);
    }
    app.save(profiles);
});
