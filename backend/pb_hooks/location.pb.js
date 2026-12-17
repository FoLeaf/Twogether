routerAdd('GET', '/api/couple/location', (e) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const location = require(__hooks + '/location.js');
    const owner = e.auth.id;
    const partner = e.app.findRecordsByFilter('members', 'space = {:space} && id != {:owner} && mustChange = false',
        '', 1, 0, { space, owner })[0];
    e.response.header().set('Cache-Control', 'no-store');
    if (!partner) return e.json(200, { sharing: false });
    return e.json(200, location.read(e.app, location.key(space, partner.id)));
}, $apis.requireAuth('members'));

routerAdd('POST', '/api/couple/location/{id}', (e) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const location = require(__hooks + '/location.js');
    const id = e.request.pathValue('id');
    location.validateId(id);
    const share = location.start(e.app, location.key(space, e.auth.id), id, e.requestInfo().body.continuous === true);
    if (!share) throw new ApiError(409, 'Share ended.');
    return e.json(200, share);
}, $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/location/{id}', (e) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const location = require(__hooks + '/location.js');
    const id = e.request.pathValue('id');
    location.validateId(id);
    const body = e.requestInfo().body;
    location.validatePoint(body);
    if (!location.update(e.app, location.key(space, e.auth.id), id, body)) throw new ApiError(409, 'Share ended.');
    return e.noContent(204);
}, $apis.requireAuth('members'));

routerAdd('DELETE', '/api/couple/location/{id}', (e) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const location = require(__hooks + '/location.js');
    const id = e.request.pathValue('id');
    location.validateId(id);
    location.stop(e.app, location.key(space, e.auth.id), id);
    return e.noContent(204);
}, $apis.requireAuth('members'));

cronAdd('expire-live-locations', '* * * * *', () => {
    require(__hooks + '/location.js').prune($app);
});
