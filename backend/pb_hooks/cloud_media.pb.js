routerAdd('POST', '/api/internal/cloud-link', (e) => require(__hooks + '/cloud_media.js').linked(e));

onRecordCreateRequest((e) => {
    require(__hooks + '/cloud_media.js').validate(e);
    e.next();
}, 'messages', 'album', 'journals', 'checklist');

onRecordUpdateRequest((e) => {
    if (e.record.collection().name === 'checklist' && !e.record.getBool('completed')) e.record.set('cloudMedia', []);
    require(__hooks + '/cloud_media.js').validate(e);
    e.next();
}, 'journals', 'checklist', 'spaces');
