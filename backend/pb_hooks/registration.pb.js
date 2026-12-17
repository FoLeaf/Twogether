routerAdd('POST', '/api/couple/register', (e) =>
    require(__hooks + '/registration.js').register(e));
routerAdd('GET', '/api/couple/pairing', (e) =>
    require(__hooks + '/registration.js').status(e), $apis.requireAuth('members'));
routerAdd('POST', '/api/couple/pairing', (e) =>
    require(__hooks + '/registration.js').change(e), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/profile', e => require(__hooks + '/registration.js').profile(e), $apis.requireAuth('members'));
