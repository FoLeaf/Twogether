routerAdd('PUT', '/api/couple/shared-events/{id}', (e) =>
    require(__hooks + '/shared_calendar.js').write(e), $apis.requireAuth('members'));

routerAdd('DELETE', '/api/couple/shared-events/{id}', (e) =>
    require(__hooks + '/shared_calendar.js').write(e, true), $apis.requireAuth('members'));

routerAdd('GET', '/api/couple/period/calendar', (e) =>
    require(__hooks + '/period.js').calendar(e), $apis.requireAuth('members'));

routerAdd('PUT', '/api/couple/period/calendar', (e) =>
    require(__hooks + '/period.js').calendar(e, true), $apis.requireAuth('members'));
