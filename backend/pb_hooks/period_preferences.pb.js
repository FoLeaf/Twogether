routerAdd('PUT', '/api/couple/period-preferences', (e) => {
    const input = e.requestInfo().body;
    // One-time onboarding for members created before registration collected gender.
    if (input.periodMode !== undefined) throw new ForbiddenError();
    if (!['female', 'male'].includes(input.gender)) throw new BadRequestError();

    let preferences;
    e.app.runInTransaction((tx) => {
        const member = tx.findRecordById('members', e.auth.id);
        if (member.getBool('mustChange') || (!member.getString('space') && !member.getString('pairingStage'))) throw new ForbiddenError();
        if (member.getString('gender')) throw new ForbiddenError();
        member.set('gender', input.gender);
        member.set('periodMode', input.gender === 'female' ? 'complete' : 'care');
        tx.save(member);
        require(__hooks + '/registration.js').savePortrait(tx, member);
        preferences = { gender: member.getString('gender'), periodMode: member.getString('periodMode') };
    });
    return e.json(200, preferences);
}, $apis.requireAuth('members'));
