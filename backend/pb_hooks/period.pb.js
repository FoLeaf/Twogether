routerAdd('GET', '/api/couple/period', (e) =>
    require(__hooks + '/period.js').handle(e), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/period', (e) =>
    require(__hooks + '/period.js').handle(e, 'configure'), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/period/sharing', (e) =>
    require(__hooks + '/period.js').handle(e, 'sharing'), $apis.requireAuth('members'));

routerAdd('GET', '/api/couple/period/activity', (e) =>
    require(__hooks + '/period.js').handle(e, 'activity'), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/period/settings', (e) =>
    require(__hooks + '/period.js').handle(e, 'settings'), $apis.requireAuth('members'));

routerAdd('POST', '/api/couple/period/prompt', (e) =>
    require(__hooks + '/period.js').handle(e, 'prompt'), $apis.requireAuth('members'));

routerAdd('GET', '/api/couple/period/card/{key}', (e) =>
    require(__hooks + '/period.js').handle(e, 'view'), $apis.requireAuth('members'));

routerAdd('POST', '/api/couple/period/card/{key}', (e) =>
    require(__hooks + '/period.js').handle(e, 'send'), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/period/card/{key}', (e) =>
    require(__hooks + '/period.js').handle(e, 'respond'), $apis.requireAuth('members'));

for (const action of ['entry', 'day', 'intimacy']) {
    for (const method of ['PUT', 'DELETE']) {
        const run = action === 'entry'
            ? (e) => require(__hooks + '/period.js').handle(e, 'entry')
            : action === 'day'
                ? (e) => require(__hooks + '/period.js').handle(e, 'day')
                : (e) => require(__hooks + '/period.js').handle(e, 'intimacy');
        routerAdd(method, '/api/couple/period/' + action + '/{key}', run, $apis.requireAuth('members'));
    }
}
