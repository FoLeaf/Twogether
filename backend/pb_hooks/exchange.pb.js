routerAdd('POST', '/api/couple/location-exchange/{id}', (e) =>
    require(__hooks + '/exchange.js').handle(e, 'start'), $apis.requireAuth('members'));

routerAdd('GET', '/api/couple/location-exchange/{id}', (e) =>
    require(__hooks + '/exchange.js').handle(e, 'view'), $apis.requireAuth('members'));

routerAdd('GET', '/api/couple/location-exchange/{id}/status', (e) =>
    require(__hooks + '/exchange.js').handle(e, 'status'), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/location-exchange/{id}', (e) =>
    require(__hooks + '/exchange.js').handle(e, 'respond'), $apis.requireAuth('members'));

routerAdd('DELETE', '/api/couple/location-exchange/{id}', (e) =>
    require(__hooks + '/exchange.js').handle(e, 'withdraw'), $apis.requireAuth('members'));

cronAdd('expire-location-exchanges', '* * * * *', () => {
    require(__hooks + '/exchange.js').prune($app);
});
