const fields = { title: 80, startDay: 10, endDay: 10, startTime: 5, endTime: 5, zone: 80, place: 160, notes: 2000 };
const idPattern = /^[a-z0-9]{15}$/;
const timePattern = /^([01]\d|2[0-3]):[0-5]\d$/;
const zonePattern = /^[A-Za-z][A-Za-z0-9_+./:-]*$/;

function eventFields(input, validateDate) {
    const values = {};
    for (const [key, length] of Object.entries(fields)) {
        if (typeof input[key] !== 'string' || input[key].length > length) throw new BadRequestError('Invalid ' + key);
        values[key] = input[key].trim();
    }
    const { title, startDay, endDay, startTime, endTime, zone } = values;
    validateDate(startDay);
    validateDate(endDay);
    if (!title || endDay < startDay || (startTime && !timePattern.test(startTime)) ||
        (endTime && (!startTime || !timePattern.test(endTime))) ||
        (endDay === startDay && endTime && endTime <= startTime) ||
        (startTime ? !zonePattern.test(zone) : zone !== '')) throw new BadRequestError('Invalid event.');
    return values;
}

exports.write = (e, deleting = false) => {
    const access = require(__hooks + '/records.js');
    const space = access.requireMember(e);
    const id = e.request.pathValue('id');
    const { revision, mutation, ...input } = e.requestInfo().body;
    if (!idPattern.test(id) || !Number.isSafeInteger(revision) || revision < 0 ||
        (!deleting && (typeof mutation !== 'string' || !idPattern.test(mutation)))) throw new BadRequestError();
    const values = deleting ? null : eventFields(input, access.validateDate);
    let row;
    let code = 200;
    e.app.runInTransaction((tx) => {
        row = tx.findRecordsByFilter('shared_events', 'id = {:id}', '', 1, 0, { id })[0];
        if (row && row.getString('space') !== space) throw new NotFoundError();
        if (!row) {
            if (deleting || revision !== 0) throw new NotFoundError();
            row = new Record(tx.findCollectionByNameOrId('shared_events'));
            row.id = id;
            row.set('space', space);
        } else if (row.getBool('deleted')) {
            code = deleting ? 200 : 410;
            return;
        } else if (!deleting && row.getString('mutation') === mutation) {
            return;
        } else if (row.getInt('revision') !== revision) {
            code = 409;
            return;
        }
        for (const key of Object.keys(fields)) row.set(key, deleting ? '' : values[key]);
        row.set('deleted', deleting);
        row.set('mutation', deleting ? '' : mutation);
        row.set('revision', revision + 1);
        tx.save(row);
    });
    if (code === 410) return e.json(code, { message: 'Event deleted.' });
    if (code === 409) return e.json(code, { current: row });
    return e.json(200, row);
};
