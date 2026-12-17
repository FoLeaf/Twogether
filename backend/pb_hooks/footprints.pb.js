onRecordCreateRequest((e) => {
    require(__hooks + '/footprints.js').initialize(e.record);
    e.next();
}, 'album');

routerAdd('PUT', '/api/couple/footprints/{id}', (e) => require(__hooks + '/footprints.js').handle(e), $apis.requireAuth('members'));
routerAdd('DELETE', '/api/couple/footprints/{id}', (e) => require(__hooks + '/footprints.js').handle(e), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/album-location/{id}', (e) => require(__hooks + '/footprints.js').handle(e, true), $apis.requireAuth('members'));
routerAdd('DELETE', '/api/couple/album-location/{id}', (e) => require(__hooks + '/footprints.js').handle(e, true), $apis.requireAuth('members'));
