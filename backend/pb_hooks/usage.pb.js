routerAdd('GET', '/api/couple/usage', (e) =>
    require(__hooks + '/usage.js').handle(e, 'read'), $apis.requireAuth('members'));
routerAdd('GET', '/api/couple/usage/preview', (e) =>
    require(__hooks + '/usage.js').handle(e, 'preview'), $apis.requireAuth('members'));
routerAdd('PUT', '/api/couple/usage', (e) =>
    require(__hooks + '/usage.js').handle(e, 'configure'), $apis.requireAuth('members'));
routerAdd('POST', '/api/couple/usage/events', (e) =>
    require(__hooks + '/usage.js').handle(e, 'upload'), $apis.requireAuth('members'));
routerAdd('POST', '/api/couple/usage/revoke', (e) => require(__hooks + '/usage.js').revoke(e));
cronAdd('prune-usage-events', '0 * * * *', () => {
    require(__hooks + '/usage.js').prune($app);
});
