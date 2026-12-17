routerAdd('GET', '/api/couple/steps', (e) => require(__hooks + '/steps.js').handle(e, 'read'), $apis.requireAuth('members'));
routerAdd('PUT', '/api/couple/steps', (e) => require(__hooks + '/steps.js').handle(e, 'configure'), $apis.requireAuth('members'));
routerAdd('PUT', '/api/couple/steps/day', (e) => require(__hooks + '/steps.js').handle(e, 'upload'), $apis.requireAuth('members'));
routerAdd('POST', '/api/couple/steps/revoke', (e) => require(__hooks + '/steps.js').revoke(e));
