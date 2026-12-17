function point(value) {
    if (!value || !Number.isFinite(value.latitude) || !Number.isFinite(value.longitude) ||
        Math.abs(value.latitude) > 90 || Math.abs(value.longitude) > 180) throw new BadRequestError('Invalid map point.');
    return { latitude: value.latitude, longitude: value.longitude };
}

function captureOf(record) {
    const raw = record.getString('photoPoint');
    return raw && raw !== 'null' ? point(JSON.parse(raw)) : null;
}

exports.initialize = (record) => {
    const original = captureOf(record);
    record.set('photoPoint', original);
    record.set('confirmedPoint', original);
    record.set('gpsSource', original ? 'present' : '');
    record.set('city', '');
    record.set('cityCenter', null);
};

exports.handle = (e, photoLocation = false) => {
    const records = require(__hooks + '/records.js');
    const space = records.requireMember(e);
    const id = e.request.pathValue('id');
    const deleting = e.request.method === 'DELETE';
    const input = e.requestInfo().body;
    let updated;
    e.app.runInTransaction(tx => {
        updated = records.scopedRecord(tx, 'album', id, space);
        if (deleting) {
            updated.set('city', '');
            updated.set('cityCenter', null);
            updated.set('confirmedPoint', null);
            updated.set('gpsSource', '');
            updated.set('photoPoint', null);
        } else if (photoLocation) {
            // The capture point stays intact across manual moves. Older albums can
            // supply it on first use after reading EXIF from the original file.
            let destination;
            if (input.mode === 'photo') {
                let capture = captureOf(updated);
                if (!capture) {
                    capture = point(input.photoPoint);
                    updated.set('photoPoint', capture);
                }
                updated.set('gpsSource', 'present');
                destination = capture;
            } else if (input.mode === 'manual') {
                destination = point(input.confirmedPoint);
            } else throw new BadRequestError('Invalid location mode.');
            updated.set('confirmedPoint', destination);
            updated.set('city', '');
            updated.set('cityCenter', null);
        } else {
            if (typeof input.city !== 'string' || !input.city.trim() || input.city.length > 100) throw new BadRequestError('Choose a city.');
            const source = input.gpsSource;
            if (!['present', 'absent', 'hidden', ''].includes(source)) throw new BadRequestError('Invalid source.');
            updated.set('city', input.city.trim());
            updated.set('cityCenter', point(input.cityCenter));
            updated.set('confirmedPoint', input.confirmedPoint ? point(input.confirmedPoint) : null);
            updated.set('gpsSource', source);
        }
        tx.save(updated);
    });
    return e.json(200, updated);
};
