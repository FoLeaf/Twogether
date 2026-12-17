onRecordValidate((e) => {
    const records = require(__hooks + '/records.js');
    records.validateDate(e.record.getString('day'));
    for (const id of e.record.getStringSlice('photos')) {
        records.scopedRecord(e.app, 'album', id, e.record.getString('space'));
    }
    return e.next();
}, 'map_pins');
