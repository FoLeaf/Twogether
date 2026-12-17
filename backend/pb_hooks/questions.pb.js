routerAdd('GET', '/api/couple/questions', (e) =>
    require(__hooks + '/questions.js').handle(e), $apis.requireAuth('members'));
routerAdd('GET', '/api/couple/questions/export', (e) =>
    require(__hooks + '/questions.js').handle(e, 'export'), $apis.requireAuth('members'));
routerAdd('POST', '/api/couple/questions/{id}', (e) =>
    require(__hooks + '/questions.js').handle(e, 'start'), $apis.requireAuth('members'));
routerAdd('PATCH', '/api/couple/questions/{id}', (e) =>
    require(__hooks + '/questions.js').handle(e, 'change'), $apis.requireAuth('members'));
routerAdd('PUT', '/api/couple/questions/{id}', (e) =>
    require(__hooks + '/questions.js').handle(e, 'answer'), $apis.requireAuth('members'));
routerAdd('DELETE', '/api/couple/questions/{id}', (e) =>
    require(__hooks + '/questions.js').handle(e, 'withdraw'), $apis.requireAuth('members'));
