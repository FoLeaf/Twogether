const prefix = 'couple:location:';
// Old clients explicitly promised a 30 minute session. New clients refresh the last
// fix hourly in the background and send a DELETE when the member turns sharing off.
const legacyLifetime = 30 * 60 * 1000;
const maxPointAge = 2 * 60 * 60 * 1000;
const freshFor = 30 * 1000;

exports.key = (space, user) => prefix + space + ':' + user;

function change(app, key, action) {
    let result;
    app.store().setFunc(key, (raw) => {
        const now = Date.now();
        const state = raw ? JSON.parse(raw) : { active: null, stopped: {} };
        for (const id of Object.keys(state.stopped)) {
            if (state.stopped[id] <= now) delete state.stopped[id];
        }
        const current = state.active;
        if (current && !current.continuous && current.expires <= now) {
            rememberStop(state, current.id, now);
            state.active = null;
        } else if (current && current.point && now - current.point.updated >= (current.continuous ? maxPointAge : freshFor)) {
            current.point = null;
        }
        result = action(state, now);
        return JSON.stringify(state);
    });
    return result;
}

function rememberStop(state, id, now) {
    state.stopped[id] = now + maxPointAge;
    const ids = Object.keys(state.stopped);
    if (ids.length > 128) delete state.stopped[ids[0]];
}

exports.start = (app, key, id, continuous = false) => change(app, key, (state, now) => {
    if (state.stopped[id]) return null;
    if (state.active && state.active.id !== id) rememberStop(state, state.active.id, now);
    if (!state.active || state.active.id !== id) {
        state.active = { id, continuous, expires: continuous ? null : now + legacyLifetime, point: null };
    }
    if (state.active.continuous) return { continuous: true };
    return { remaining: state.active.expires - now };
});

exports.update = (app, key, id, point) => change(app, key, (state, now) => {
    if (!state.active || state.active.id !== id) return false;
    const updated = now - point.age;
    if (!state.active.point || state.active.point.updated < updated) {
        state.active.point = {
            latitude: point.latitude, longitude: point.longitude,
            accuracy: point.accuracy, approximate: point.approximate, updated,
        };
    }
    return true;
});

exports.stop = (app, key, id) => change(app, key, (state, now) => {
    rememberStop(state, id, now);
    if (state.active && state.active.id === id) state.active = null;
});

exports.read = (app, key) => change(app, key, (state, now) => {
    const current = state.active;
    if (!current) return { sharing: false };
    const point = current.point;
    return {
        sharing: true, continuous: Boolean(current.continuous),
        remaining: current.continuous ? maxPointAge : current.expires - now,
        validFor: current.continuous ? maxPointAge : freshFor,
        point: point && { ...point, age: now - point.updated },
    };
});

exports.prune = (app) => {
    for (const key of app.store().keys()) {
        if (key.startsWith(prefix)) change(app, key, () => null);
    }
};

exports.validateId = (id) => {
    if (typeof id !== 'string' || !/^[a-z0-9]{15}$/.test(id)) throw new BadRequestError('Invalid share id.');
};

exports.validatePoint = (p) => {
    const inRange = (value, min, max) => Number.isFinite(value) && value >= min && value <= max;
    if (!inRange(p.latitude, -90, 90) || !inRange(p.longitude, -180, 180) ||
        !inRange(p.accuracy, 0, 200000) || !inRange(p.age, 0, freshFor - 1) || typeof p.approximate !== 'boolean') {
        throw new BadRequestError('Invalid location.');
    }
};
