const otaNoCache = (e) => {
    e.response.header().set('Cache-Control', 'private, no-store');
    return e.next();
};

routerAdd('GET', '/api/couple/updates/latest', (e) => {
    const release = require(`${__hooks}/ota.js`).latest(e);
    return release ? e.json(200, release) : e.noContent(204);
}, otaNoCache, $apis.requireAuth('members'));

routerAdd('GET', '/api/couple/updates/apk/{versionCode}', (e) => {
    const release = require(`${__hooks}/ota.js`).latest(e);
    if (!release || String(release.versionCode) !== e.request.pathValue('versionCode')) throw new NotFoundError();
    e.response.header().set('X-Accel-Redirect', `/internal/twogether-ota/${release.versionCode}/${release.sha256}.apk`);
    return e.noContent(200);
}, otaNoCache, $apis.requireAuth('members'));
