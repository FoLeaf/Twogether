// Stock PocketBase has no native handler. Switch routes and delivery together.
if (!$app.store().get('twogether.go.letters')) {
    routerAdd('GET', '/api/couple/letters', (e) =>
        require(__hooks + '/widget.js').list(e), $apis.requireAuth('members'));
    routerAdd('PUT', '/api/couple/letters/{id}', (e) =>
        require(__hooks + '/widget.js').schedule(e), $apis.requireAuth('members'));
    routerAdd('DELETE', '/api/couple/letters/{id}', (e) =>
        require(__hooks + '/widget.js').cancel(e), $apis.requireAuth('members'));

    cronAdd('widget_letters', '* * * * *', () => {
        require(__hooks + '/widget.js').deliver($app, Date.now());
    });
}
