onRecordCreateRequest(e => {
    require(__hooks + '/records.js').validateBook(e);
    e.next();
}, 'photo_books');

onRecordUpdateRequest(e => {
    require(__hooks + '/records.js').validateBook(e);
    e.next();
}, 'photo_books');
