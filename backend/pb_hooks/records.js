exports.requireMember = (e) => {
    const space = e.auth?.getString('space');
    if (!space || e.auth.getBool('mustChange')) throw new ForbiddenError();
    return space;
};

exports.scopedRecord = (app, collection, id, space) => {
    const records = app.findRecordsByFilter(collection, 'id = {:id} && space = {:space}', '', 1, 0, { id, space });
    if (!records.length) throw new NotFoundError();
    return records[0];
};

exports.keepShare = (e, keep) => {
    const space = exports.requireMember(e);
    let message;
    e.app.runInTransaction((tx) => {
        message = exports.scopedRecord(tx, 'messages', e.request.pathValue('id'), space);
        if (message.getString('kind') !== 'share' || message.getBool('recalled')) throw new NotFoundError();
        const keeper = message.getString('keptBy');
        if (keep === Boolean(keeper)) return;
        if (!keep && keeper !== e.auth.id) throw new ForbiddenError();
        message.set('keptBy', keep ? e.auth.id : '');
        message.set('keptAt', keep ? new Date().toISOString() : '');
        tx.save(message);
    });
    return e.json(200, message);
};

exports.validateDate = (day) => {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) throw new BadRequestError('Invalid date.');
    const date = new Date(`${day}T00:00:00Z`);
    if (isNaN(date.getTime()) || date.toISOString().slice(0, 10) !== day) throw new BadRequestError('Invalid date.');
};

exports.validateJournal = (record) => {
    if (record.getString('day')) exports.validateDate(record.getString('day'));
    const hasPhotos = record.getStringSlice('photos').length || record.getUnsavedFiles('photos').length ||
        require(__hooks + '/cloud_media.js').refs(record).length;
    if (!record.getString('body').trim() && !hasPhotos) {
        throw new BadRequestError('A journal needs text or a photo.');
    }
};

exports.validateCompletion = (record) => {
    if (record.getBool('completed')) {
        const day = record.getString('completionDay');
        if (day) exports.validateDate(day);
    } else {
        for (const field of ['completionDay', 'completionPlace', 'completionNotes']) record.set(field, '');
        record.set('completionKept', false);
        record.set('completionMedia', []);
        record.set('cloudMedia', []);
    }
};

exports.validateBook = e => {
    const space = exports.requireMember(e);
    const ids = e.record.getStringSlice('photos');
    const title = e.record.getString('name').trim();
    if (!title || e.record.getString('space') !== space) throw new BadRequestError('Invalid book.');
    e.record.set('name', title);
    // Validate the resulting relation, including additions via the photos+ modifier.
    const count = new DynamicModel({n: 0});
    e.app.db().newQuery('SELECT count(*) AS n FROM album WHERE space = {:space} AND id IN (SELECT value FROM json_each({:ids}))')
        .bind({space, ids: JSON.stringify(ids)}).one(count);
    if (count.n !== ids.length) throw new BadRequestError('Invalid photo selection.');
};
