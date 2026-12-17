const profiles = 'period_profiles';
const entries = 'period_entries';
const notes = 'period_notes';
const intimate = 'period_intimacy';
const cards = 'period_cards';
const legacyNoteFields = ['flow', 'pain', 'mood'];
const dayFields = [...legacyNoteFields, 'performance', 'spotting'];
const levels = {
    flow: ['极少', '少量', '中量', '大量', '极多'],
    pain: ['不痛', '轻微痛', '比较痛', '非常痛', '剧烈痛'],
    mood: ['很难过', '难过', '一般', '开心', '很开心'],
    spotting: ['有', '无', '点状', '少量', '较多'],
    performance: ['很糟糕', '一般般', '还不错', '非常棒', '超级棒'],
};
const dayMillis = 86_400_000;

const dateAt = (millis) => new Date(millis).toISOString().slice(0, 10);
const today = () => dateAt(Date.now() + 8 * 60 * 60 * 1000);
const midnight = (day) => Date.parse(day + 'T00:00:00Z');
const own = (app, name, owner, sort = '') => app.findRecordsByFilter(name, 'owner = {:owner}', sort, 0, 0, { owner });
const firstOwned = (app, name, owner, sort = '') => app.findRecordsByFilter(name, 'owner = {:owner}', sort, 1, 0, { owner })[0];
const profileOf = (app, owner) => firstOwned(app, profiles, owner);
const latestEntry = (app, owner) => firstOwned(app, entries, owner, '-start');
const isActive = (entry) => Boolean(entry && !entry.getString('end') && !entry.getBool('endUnknown'));
const enabled = (profile) => profile && !profile.getBool('disabled');
const shared = (profile) => enabled(profile) && profile.getBool('sharing');

function add(app, collection, owner) {
    const record = new Record(app.findCollectionByNameOrId(collection));
    record.set('owner', owner);
    return record;
}

function median(values) {
    const sorted = values.slice().sort((a, b) => a - b);
    const mid = Math.floor(sorted.length / 2);
    return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
}

function estimatedDuration(periods) {
    const days = periods.slice(0, 7).filter(p => p.getString('end')).map(p =>
        1 + (midnight(p.getString('end')) - midnight(p.getString('start'))) / dayMillis);
    // With no recorded end, mark only the next start.
    return days.length ? Math.round(median(days)) : 1;
}

// Only compare consecutive start dates. Never fill in presumed missing periods.
function status(profile, periods, privateView = false) {
    const latest = periods[0];
    if (!enabled(profile) || !latest) return { next: '', active: false };
    const base = midnight(latest.getString('start'));
    const day = offset => dateAt(base + offset * dayMillis);
    const active = isActive(latest);
    const starts = periods.slice(0, 7).map(entry => midnight(entry.getString('start')));
    const lengths = starts.slice(1).map((start, i) => (starts[i] - start) / dayMillis)
        .filter(days => days >= 21 && days <= 35);
    const excluded = lengths.length < starts.length - 1;
    const typical = lengths.length ? Math.round(median(lengths)) : profile.getInt('cycle');
    const through = active ? today() : latest.getString('end') || latest.getString('start');
    if ((excluded && lengths.length < 2) || estimatedDuration(periods) >= typical || day(typical) <= through) {
        return { next: '', active };
    }
    if (lengths.length < 3) return { next: day(typical), active };
    const deviations = lengths.map(length => Math.abs(length - typical));
    // Empirical spread only. This is not a confidence interval.
    const spread = Math.max(1, Math.ceil(1.5 * median(deviations)));
    const next = day(typical);
    return {
        next, active,
        ...(privateView ? { estimate: { samples: lengths.length, days: typical,
            from: day(Math.max(1, typical - spread)), through: day(typical + spread) } } : {}),
    };
}

function recent(app, owner) {
    return app.findRecordsByFilter(entries, 'owner = {:owner}', '-start', 7, 0, { owner });
}

function partnerOf(app, space, owner) {
    return app.findRecordsByFilter('members', 'space = {:space} && id != {:owner} && mustChange = false', '', 1, 0, { space, owner })[0];
}

function dayNote(app, owner, day) {
    return app.findRecordsByFilter(notes, 'owner = {:owner} && day = {:day}', '', 1, 0, { owner, day })[0];
}

function recordedOn(app, owner, day) {
    const latest = latestEntry(app, owner);
    if (isActive(latest) && latest.getString('start') <= day) return true;
    return app.findRecordsByFilter(entries,
        'owner = {:owner} && start <= {:day} && end >= {:day}', '', 1, 0, { owner, day }).length > 0;
}

function prompt(app, profile, asPartner) {
    if (!enabled(profile) || (asPartner && (!shared(profile) || !profile.getBool('allowPerformance')))) return false;
    const day = today();
    if (new Date(Date.now() + 8 * 60 * 60 * 1000).getUTCHours() < 16 ||
        profile.getString(asPartner ? 'partnerPromptDay' : 'ownerPromptDay') === day) return false;
    const owner = profile.getString('owner');
    if (!recordedOn(app, owner, day)) return false;
    return !dayNote(app, owner, day)?.getString('performance');
}

function activity(app, owner, space, profile) {
    const partner = partnerOf(app, space, owner);
    const partnerProfile = partner && profileOf(app, partner.id);
    const incoming = app.findRecordsByFilter(cards, 'pendingFor = {:owner} && space = {:space}', 'created', 25, 0, { owner, space });
    const history = shared(partnerProfile) ? recent(app, partner.id) : [];
    const summary = shared(partnerProfile) ? status(partnerProfile, history) : null;
    if (summary && history[0]?.getString('end') === today()) summary.endedToday = true;
    if (summary && partnerProfile.getBool('allowPerformance')) summary.canSelfReport = true;
    return {
        partner: summary,
        hasPartner: Boolean(partner),
        canInvite: Boolean(partner && partner.getString('gender') === 'female' && !partnerProfile),
        inbox: incoming.map(card => ({ id: card.id, kind: card.getString('kind') })),
        performancePrompt: prompt(app, profile, false),
        partnerPerformancePrompt: prompt(app, partnerProfile, true),
    };
}

function snapshot(app, owner, space) {
    const profile = profileOf(app, owner);
    const periods = own(app, entries, owner, '-start');
    return {
        ...activity(app, owner, space, profile),
        recordFieldSelection: true,
        dayPatch: true,
        combinedEntry: true,
        careLetter: true,
        profile: profile ? {
            cycle: profile.getInt('cycle'), duration: profile.getInt('duration'), reminder: profile.getBool('reminder'),
            sharing: shared(profile), autoStart: profile.getBool('autoStart'), autoEnd: profile.getBool('autoEnd'),
            disabled: profile.getBool('disabled'), showIntimacy: profile.getBool('showIntimacy'),
            allowPerformance: profile.getBool('allowPerformance'), seenGuide: profile.getBool('seenGuide'),
            showOvulation: true, useHistory: true,
            calendarSharing: enabled(profile) && profile.getBool('calendarSharing'),
        } : null,
        entries: periods.map(item => ({
            id: item.id, start: item.getString('start'), end: item.getString('end'), endUnknown: item.getBool('endUnknown'),
        })),
        notes: own(app, notes, owner, '-day').map(item => ({
            day: item.getString('day'), flow: item.getString('flow'), pain: item.getString('pain'), mood: item.getString('mood'),
            ...(item.getString('performance') ? { performance: item.getString('performance') } : {}),
            ...(item.getString('spotting') ? { spotting: item.getString('spotting') } : {}),
        })),
        intimacy: own(app, intimate, owner, '-day,-hasHour,-hour').map(item => ({
            id: item.id, day: item.getString('day'), count: item.getInt('count'),
            hour: item.getBool('hasHour') ? item.getInt('hour') : null,
            measure: item.getString('measure') || null,
        })),
        ...status(profile, periods, true),
    };
}

function checkDay(day) {
    if (typeof day !== 'string') throw new BadRequestError('Invalid date.');
    require(__hooks + '/records.js').validateDate(day);
    if (day > today()) throw new BadRequestError('Future records are unavailable.');
}

function configure(tx, owner, input, acceptedSetup = '') {
    if (tx.findRecordById('members', owner).getString('gender') !== 'female') throw new ForbiddenError();
    const { start, cycle, duration, reminder, ongoing, end = '' } = input;
    if (!Number.isInteger(cycle) || !Number.isInteger(duration) || cycle < 1 || cycle > 366 ||
        duration < 1 || duration > cycle || typeof reminder !== 'boolean' ||
        (ongoing !== undefined && typeof ongoing !== 'boolean') || typeof end !== 'string') throw new BadRequestError('Invalid cycle.');
    let profile = profileOf(tx, owner);
    if (profile && !enabled(profile)) throw new ForbiddenError();
    if ((cycle < 17 || cycle > 60) && cycle !== profile?.getInt('cycle')) throw new BadRequestError('cycle_range');
    if ((duration < 3 || duration > 15) && duration !== profile?.getInt('duration')) throw new BadRequestError('duration_range');
    const opening = !profile;
    if (opening) {
        checkDay(start);
        if (end) {
            checkDay(end);
            if (end < start || ongoing !== false) throw new BadRequestError('end_before_start');
        }
        profile = add(tx, profiles, owner);
        profile.set('showIntimacy', true);
        profile.set('useHistory', true);
        profile.set('showOvulation', true);
        const first = add(tx, entries, owner);
        first.set('start', start);
        first.set('end', end);
        first.set('endUnknown', ongoing === false && !end);
        tx.save(first);
    }
    profile.set('cycle', cycle);
    profile.set('duration', duration);
    profile.set('reminder', reminder);
    tx.save(profile);
    if (opening) {
        const space = tx.findRecordById('members', owner).getString('space');
        const drafts = pendingSetups(tx, space, owner);
        for (const draft of drafts) {
            if (draft.id !== acceptedSetup) finishCard(tx, tx.findRecordById('messages', draft.id), draft, 'revoked');
        }
    } else invalidateRecordDependentCards(tx, profile);
}

function checkOverlap(tx, owner, id, start, end, unknown) {
    const last = end || (unknown ? start : today());
    const existing = tx.findRecordsByFilter(entries, 'owner = {:owner} && id != {:id} && start <= {:last}', '-start', 0, 0,
        { owner, id, last });
    const latest = latestEntry(tx, owner);
    const conflict = existing.some(item => {
        const through = item.getString('end') || (item.id === latest?.id && isActive(item) ? today() : item.getString('start'));
        return through >= start;
    });
    if (conflict) throw new BadRequestError('period_overlap');
}

function changeEntry(tx, owner, id, input, deleting, space) {
    require(__hooks + '/location.js').validateId(id);
    const matches = tx.findRecordsByFilter(entries, 'id = {:id}', '', 1, 0, { id });
    let record = matches[0];
    if (record && record.getString('owner') !== owner) throw new NotFoundError();
    const profile = profileOf(tx, owner);
    if (!enabled(profile)) throw new BadRequestError('Set up the calendar first.');
    if (deleting) {
        if (record) {
            tx.delete(record);
            invalidateRecordDependentCards(tx, profile);
        }
        return;
    }
    const { start, end } = input;
    checkDay(start);
    if (end !== '') {
        checkDay(end);
        if (end < start) throw new BadRequestError('End date precedes start date.');
    }
    const confirmingStart = input.confirm === 'start';
    const confirmingEnd = input.confirm === 'end';
    if (confirmingStart || confirmingEnd) {
        if (record && record.getString('start') === start && record.getString('end') === end &&
            ((confirmingEnd && end) || (confirmingStart && isActive(record)))) return;
        const latest = latestEntry(tx, owner);
        if (confirmingStart && (record || end || isActive(latest) || (latest && start <= latest.getString('start')))) {
            throw new BadRequestError('Refresh the calendar before starting a period.');
        }
        if (confirmingEnd && (!isActive(latest) || latest.id !== id || start !== latest.getString('start') || !end)) {
            throw new BadRequestError('Refresh the calendar before ending a period.');
        }
    }
    const unknown = !end && (typeof input.endUnknown === 'boolean' ? input.endUnknown : record?.getBool('endUnknown') === true);
    if (!record || record.getString('start') !== start || record.getString('end') !== end || record.getBool('endUnknown') !== unknown) {
        checkOverlap(tx, owner, id, start, end, unknown);
    }
    const announceStart = confirmingStart && start === today() && profile.getBool('autoStart');
    const announceEnd = confirmingEnd && end === today() && profile.getBool('autoEnd');
    if (!record) {
        record = add(tx, entries, owner);
        record.id = id;
    }
    record.set('start', start);
    record.set('end', end);
    record.set('endUnknown', unknown);
    tx.save(record);
    invalidateRecordDependentCards(tx, profile);
    for (const field of ['flow', 'pain']) {
        if (input[field] !== undefined) changeNote(tx, owner, start, { field, value: input[field], canonical: true }, false);
    }
    if (space && profile.getBool('sharing') && (announceStart || announceEnd)) {
        const message = new Record(tx.findCollectionByNameOrId('messages'));
        createCard(tx, message, profile, space, owner, announceStart ? 'start' : 'end', { start, end });
    }
}

function changeNote(tx, owner, day, input, deleting) {
    checkDay(day);
    const existing = dayNote(tx, owner, day);
    if (!enabled(profileOf(tx, owner))) throw new BadRequestError('Set up the calendar first.');
    if (deleting) {
        if (existing) tx.delete(existing);
        return;
    }
    const record = existing || add(tx, notes, owner);
    record.set('day', day);
    if (input.patch !== undefined || input.field !== undefined) {
        // A quick entry changes only the fields the user touched, in one transaction.
        const batch = input.patch !== undefined;
        const changes = batch ? input.patch : { [input.field]: input.value };
        if (!changes || typeof changes !== 'object' || Array.isArray(changes) || !Object.keys(changes).length ||
            (!batch && typeof input.field !== 'string')) throw new BadRequestError('Invalid daily note.');
        for (const field of Object.keys(changes)) {
            const value = changes[field];
            if (!dayFields.includes(field) || typeof value !== 'string' || value.length > 80 ||
                ((batch || input.canonical || field === 'spotting') && value !== '' && !levels[field].includes(value))) {
                throw new BadRequestError('Invalid daily note.');
            }
            record.set(field, value.trim());
        }
        if (dayFields.every(field => !record.getString(field))) {
            if (existing) tx.delete(existing);
            return;
        }
        tx.save(record);
        return;
    }
    for (const field of legacyNoteFields) {
        if (typeof input[field] !== 'string' || input[field].length > 80) throw new BadRequestError('Invalid daily note.');
        record.set(field, input[field].trim());
    }
    tx.save(record);
}

function changeIntimacy(tx, owner, id, input, deleting) {
    require(__hooks + '/location.js').validateId(id);
    const existing = tx.findRecordsByFilter(intimate, 'id = {:id}', '', 1, 0, { id })[0];
    if (existing && existing.getString('owner') !== owner) throw new NotFoundError();
    if (!enabled(profileOf(tx, owner))) throw new ForbiddenError();
    if (deleting) {
        if (existing) tx.delete(existing);
        return;
    }
    const { day, count } = input;
    const hour = input.hour ?? null;
    const measure = input.measure ?? '';
    checkDay(day);
    if ((hour !== null && (!Number.isInteger(hour) || hour < 0 || hour > 23)) ||
        !Number.isInteger(count) || count < 1 || count > 99 ||
        (measure !== '' && !['none', 'condom', 'pill', 'emergency', 'withdrawal', 'other'].includes(measure))) {
        throw new BadRequestError();
    }
    const record = existing || add(tx, intimate, owner);
    record.id = id;
    for (const [key, value] of Object.entries({ day, hour: hour ?? 0, hasHour: hour !== null, count, measure })) {
        record.set(key, value);
    }
    tx.save(record);
}

function stopSharing(tx, profile) {
    if (profile.getBool('sharing') || !profile.getBool('disabled')) {
        const epoch = profile.getInt('epoch');
        const cards = tx.findAllRecords('period_cards', $dbx.exp('profile = {:profile} AND epoch = {:epoch}', {
            profile: profile.id, epoch,
        }));
        for (const card of cards) {
            const message = tx.findRecordById('messages', card.id);
            message.set('periodState', 'revoked');
            tx.save(message);
            tx.delete(card);
        }
        if (cards.length || profile.getBool('sharing')) profile.set('epoch', epoch + 1);
    }
    for (const field of ['sharing', 'calendarSharing', 'autoStart', 'autoEnd', 'allowPerformance']) profile.set(field, false);
}

function sharing(tx, owner, input) {
    const profile = profileOf(tx, owner);
    if (!profile) throw new BadRequestError('Set up the calendar first.');
    if (['sharing', 'autoStart', 'autoEnd'].some(field => typeof input[field] !== 'boolean')) throw new BadRequestError();
    if (input.sharing && !enabled(profile)) throw new ForbiddenError();
    if (!input.sharing) stopSharing(tx, profile);
    for (const field of ['sharing', 'autoStart', 'autoEnd']) profile.set(field, input[field]);
    tx.save(profile);
}

function settings(tx, owner, input) {
    const profile = profileOf(tx, owner);
    if (!profile) throw new NotFoundError();
    if (input.disabled === true && input.allowPerformance === true) throw new BadRequestError();
    for (const name of ['disabled', 'showIntimacy', 'allowPerformance', 'seenGuide', 'showOvulation', 'useHistory']) {
        if (input[name] === undefined) continue;
        if (typeof input[name] !== 'boolean') throw new BadRequestError();
        if (name === 'allowPerformance' && input[name] && !shared(profile)) throw new ForbiddenError();
        if (name === 'allowPerformance' && !input[name] && profile.getBool('allowPerformance')) {
            const pending = tx.findRecordsByFilter(cards, 'profile = {:profile} && kind = "performance" && pendingFor != ""',
                '', 0, 0, { profile: profile.id });
            for (const card of pending) finishCard(tx, tx.findRecordById('messages', card.id), card, 'revoked');
        }
        if (name === 'disabled' && input[name]) {
            stopSharing(tx, profile);
            profile.set('calendarSharing', false);
        }
        profile.set(name, name === 'showOvulation' || name === 'useHistory' ? true : input[name]);
    }
    tx.save(profile);
}

function claimPrompt(tx, owner, space, input) {
    const asPartner = input.partner === true;
    const profile = profileOf(tx, asPartner ? partnerOf(tx, space, owner)?.id || '' : owner);
    if (!prompt(tx, profile, asPartner)) return { claimed: false };
    profile.set(asPartner ? 'partnerPromptDay' : 'ownerPromptDay', today());
    tx.save(profile);
    return { claimed: true };
}

const sharedKinds = ['record', 'start', 'end', 'opened', 'intimacy', 'invite', 'selfReport'];
const quizAnswers = (tx, profile) => [
    latestEntry(tx, profile.getString('owner'))?.getString('start') || '',
    String(profile.getInt('cycle')), String(profile.getInt('duration')),
];

function invalidateRecordDependentCards(tx, profile) {
    if (!shared(profile)) return;
    const pending = tx.findRecordsByFilter(cards,
        'profile = {:profile} && epoch = {:epoch} && (kind = "quiz" || kind = "performance") && pendingFor != ""',
        '', 0, 0, { profile: profile.id, epoch: profile.getInt('epoch') });
    const owner = profile.getString('owner');
    const quiz = pending.some(card => card.getString('kind') === 'quiz') ? JSON.stringify(quizAnswers(tx, profile)) : '';
    for (const card of pending) {
        const payload = JSON.parse(card.getString('payload'));
        const stale = card.getString('kind') === 'quiz' ? JSON.stringify(payload.answers) !== quiz : !recordedOn(tx, owner, payload.day);
        if (stale) finishCard(tx, tx.findRecordById('messages', card.id), card, 'revoked');
    }
}

function createCard(tx, message, profile, space, owner, kind, payload, pendingFor = '') {
    message.set('space', space);
    message.set('owner', owner);
    message.set('kind', 'period');
    const state = sharedKinds.includes(kind) || (kind === 'care' && payload.text) ? 'shared' : 'waiting';
    message.set('periodState', state);
    tx.save(message);
    const card = new Record(tx.findCollectionByNameOrId(cards));
    card.id = message.id;
    if (profile) {
        card.set('profile', profile.id);
        card.set('epoch', profile.getInt('epoch'));
    }
    card.set('space', space);
    card.set('pendingFor', pendingFor);
    card.set('kind', kind);
    card.set('payload', payload);
    tx.save(card);
    return { state, kind, payload: publicPayload(kind, payload) };
}

function pendingSetups(tx, space, owner) {
    return tx.findRecordsByFilter(cards, 'space = {:space} && kind = "setup" && pendingFor != ""', '', 0, 0, { space })
        .filter(card => tx.findRecordById('messages', card.id).getString('owner') === owner);
}

function quizScore(payload) {
    const { checks } = payload;
    const correct = checks.filter(Boolean).length;
    return { correct, wrong: checks.length - correct };
}

function publicPayload(kind, payload, participant = false) {
    if (kind !== 'quiz') return payload;
    return { ...quizScore(payload), ...(participant ? { checks: payload.checks } : {}) };
}

function createReceipt(tx, message, profile, space, owner, payload) {
    const receipt = new Record(tx.findCollectionByNameOrId('messages'));
    receipt.set('reply', message.id);
    createCard(tx, receipt, profile, space, owner, 'record', payload);
    return receipt.id;
}

function sendNewCard(tx, space, owner, id, input) {
    const kind = input.kind;
    if (![...sharedKinds.filter(item => item !== 'start' && item !== 'end'), 'care', 'request', 'proposal', 'setup', 'performance',
        'quiz', 'painProposal'].includes(kind)) throw new BadRequestError();
    const partner = partnerOf(tx, space, owner);
    if (!partner) throw new ForbiddenError();
    const pendingFor = ['request', 'proposal', 'setup', 'performance', 'quiz', 'painProposal'].includes(kind) ? partner.id : '';
    let profileOwner = owner;
    let reply;
    if (input.reply) {
        reply = require(__hooks + '/records.js').scopedRecord(tx, 'messages', input.reply, space);
        if (kind !== 'care' || reply.getString('kind') !== 'period' || reply.getString('owner') === owner ||
            reply.getString('periodState') !== 'shared') throw new ForbiddenError();
        profileOwner = reply.getString('owner');
    } else if (['proposal', 'performance', 'selfReport', 'painProposal'].includes(kind) ||
        (input.partner === true && ['request', 'care'].includes(kind))) profileOwner = partner.id;

    if (kind === 'invite' && (partner.getString('gender') !== 'female' || profileOf(tx, partner.id))) throw new ForbiddenError();
    if (kind === 'setup' && tx.findRecordById('members', owner).getString('gender') !== 'female') throw new ForbiddenError();
    const preSetup = ['invite', 'setup'].includes(kind);
    const profile = preSetup ? null : profileOf(tx, profileOwner);
    if (!preSetup && !shared(profile)) throw new ForbiddenError();
    if (kind === 'setup' && (profileOf(tx, owner) || pendingSetups(tx, space, owner).length)) {
        throw new BadRequestError('setup_pending');
    }
    let payload = {};
    if (kind === 'record') {
        if (input.day) {
            const note = dayNote(tx, owner, input.day);
            if (!note) throw new NotFoundError();
            const fields = input.fields === undefined ? legacyNoteFields : input.fields;
            if (!Array.isArray(fields) || fields.length === 0 || fields.length > dayFields.length ||
                fields.some(field => !dayFields.includes(field))) throw new BadRequestError('Invalid record fields.');
            payload = { day: note.getString('day') };
            for (const field of fields) payload[field] = note.getString(field);
        } else {
            const entry = tx.findRecordsByFilter(entries, 'id = {:id} && owner = {:owner}', '', 1, 0, { id: input.entry, owner })[0];
            if (!entry) throw new NotFoundError();
            payload = { start: entry.getString('start'), end: entry.getString('end') };
        }
    } else if (kind === 'intimacy') {
        const record = tx.findRecordsByFilter(intimate, 'id = {:id} && owner = {:owner}', '', 1, 0, { id: input.record, owner })[0];
        if (!record) throw new NotFoundError();
        payload = { day: record.getString('day') };
    } else if (kind === 'care' && input.text !== undefined) {
        // A standalone letter has no chat reply target. It is scoped to the partner's current sharing epoch.
        if (profileOwner !== partner.id || typeof input.text !== 'string' || !input.text.trim() ||
            Array.from(input.text.trim()).length > 400) throw new BadRequestError('Invalid care letter.');
        payload = { text: input.text.trim() };
    } else if (kind === 'request' && input.text !== undefined) {
        if (typeof input.text !== 'string' || !input.text.trim() || Array.from(input.text.trim()).length > 22) {
            throw new BadRequestError('Invalid request text.');
        }
        payload = { text: input.text.trim() };
    } else if (kind === 'proposal') {
        const { start, end } = input;
        checkDay(start);
        if (end !== '') checkDay(end);
        if (end && end < start) throw new BadRequestError();
        payload = { start, end, ...(typeof input.endUnknown === 'boolean' ? { endUnknown: !end && input.endUnknown } : {}) };
    } else if (kind === 'painProposal') {
        checkDay(input.day);
        if (!levels.pain.includes(input.value)) throw new BadRequestError();
        payload = { day: input.day, pain: input.value };
    } else if (kind === 'performance') {
        const day = today();
        if (!profile.getBool('allowPerformance') || profile.getString('partnerPromptDay') !== day ||
            profile.getString('performanceDay') === day || !levels.performance.includes(input.value) ||
            !recordedOn(tx, profileOwner, day) || dayNote(tx, profileOwner, day)?.getString('performance')) {
            throw new ForbiddenError('performance_unavailable');
        }
        profile.set('performanceDay', day);
        tx.save(profile);
        payload = { day, performance: input.value };
    } else if (kind === 'selfReport') {
        if (!profile.getBool('allowPerformance') || !levels.performance.includes(input.value)) throw new ForbiddenError();
        payload = { day: today(), performance: input.value };
    } else if (kind === 'quiz') {
        const answers = quizAnswers(tx, profile);
        if (!answers[0]) throw new BadRequestError('quiz_no_start');
        const existing = tx.findRecordsByFilter(cards, 'profile = {:profile} && kind = "quiz" && pendingFor = {:pending}',
            '', 0, 0, { profile: profile.id, pending: partner.id });
        for (const card of existing) {
            const current = JSON.parse(card.getString('payload'));
            if (JSON.stringify(current.answers) === JSON.stringify(answers)) throw new BadRequestError('quiz_pending');
            finishCard(tx, tx.findRecordById('messages', card.id), card, 'revoked');
        }
        payload = { answers, checks: [] };
    }
    const message = new Record(tx.findCollectionByNameOrId('messages'));
    message.id = id;
    if (reply) message.set('reply', reply.id);
    return createCard(tx, message, profile, space, owner, kind, payload, pendingFor);
}

function finishCard(tx, message, card, state) {
    card.set('pendingFor', '');
    message.set('periodState', state);
    tx.save(card);
    tx.save(message);
    return state;
}

function setupData(input) {
    const { start, cycle, duration, end = '', ongoing } = input;
    checkDay(start);
    if (end) checkDay(end);
    if (typeof ongoing !== 'boolean' || typeof end !== 'string' || (end && (end < start || ongoing)) ||
        !Number.isInteger(cycle) || cycle < 17 || cycle > 60 || !Number.isInteger(duration) ||
        duration < 3 || duration > 15) throw new BadRequestError();
    return { start, cycle, duration, end, ongoing };
}

function respondCard(tx, space, owner, message, card, profile, input, payload, state, kind) {
    const sentByCaller = message.getString('owner') === owner;
    if (kind === 'setup') {
        if (state === 'waiting' && !sentByCaller && card.getString('pendingFor') === owner && input.action === 'submit') {
            const updated = setupData(input);
            card.set('payload', updated);
            card.set('pendingFor', message.getString('owner'));
            tx.save(card);
            message.set('periodState', 'submitted');
            tx.save(message);
            return { state: 'submitted', payload: updated };
        }
        if (sentByCaller && state === 'submitted' && typeof input.accept === 'boolean') {
            if (input.accept) {
                if (profileOf(tx, owner)) throw new ForbiddenError();
                payload = setupData(input);
                configure(tx, owner, { ...payload, reminder: false }, card.id);
                const created = profileOf(tx, owner);
                card.set('profile', created.id);
                card.set('epoch', created.getInt('epoch'));
                card.set('payload', payload);
            }
            return { state: finishCard(tx, message, card, input.accept ? 'accepted' : 'rejected'), payload };
        }
        if (state === 'waiting' && sentByCaller && input.accept === false) {
            return { state: finishCard(tx, message, card, 'rejected'), payload };
        }
        if (state === 'accepted' || state === 'rejected' || (state === 'submitted' && !sentByCaller && input.action === 'submit')) {
            return { state, payload };
        }
        throw new ForbiddenError();
    }
    if (sentByCaller || (['proposal', 'painProposal', 'performance'].includes(kind) && profile.getString('owner') !== owner)) {
        throw new ForbiddenError();
    }
    if (state !== 'waiting') return { state, payload };
    if (kind === 'quiz') {
        if (input.action === 'quit') return { state: finishCard(tx, message, card, 'rejected'), payload };
        if (!Number.isInteger(input.step) || input.step < 0 || input.step > payload.checks.length ||
            input.step > 2 || typeof input.answer !== 'string') throw new BadRequestError();
        if (input.step === payload.checks.length) {
            payload.checks.push(payload.answers[input.step] === input.answer);
            const finished = payload.checks.length === 3;
            if (finished) payload.receipt = createReceipt(tx, message, profile, space, owner, { ...quizScore(payload), quizResult: true });
            card.set('payload', payload);
            if (finished) state = finishCard(tx, message, card, 'accepted');
            else tx.save(card);
        }
        return { state, payload };
    }
    if (typeof input.accept !== 'boolean') throw new BadRequestError();
    let reminder;
    if (input.accept && kind === 'proposal') {
        const previous = latestEntry(tx, owner);
        if (payload.endUnknown === undefined && isActive(previous) && previous.getString('start') < payload.start) {
            previous.set('endUnknown', true);
            tx.save(previous);
        }
        changeEntry(tx, owner, card.id, payload, false, space);
        const calendar = status(profile, recent(tx, owner));
        reminder = { day: profile.getBool('reminder') ? calendar.next : '', cycle: profile.getInt('cycle') };
    }
    if (input.accept && kind === 'performance') {
        if (!profile.getBool('allowPerformance')) throw new ForbiddenError();
        const selfRating = payload.performance;
        const value = input.value === undefined ? selfRating : input.value;
        if (!levels.performance.includes(value)) throw new BadRequestError();
        changeNote(tx, owner, payload.day, { field: 'performance', value, canonical: true }, false);
        createReceipt(tx, message, profile, space, owner, {
            day: payload.day, performance: value, performanceReceipt: true,
        });
        payload = { day: payload.day, performance: value, selfRating };
        card.set('payload', payload);
    }
    if (input.accept && kind === 'painProposal') {
        changeNote(tx, owner, payload.day, { field: 'pain', value: payload.pain, canonical: true }, false);
    }
    return { state: finishCard(tx, message, card, input.accept ? 'accepted' : 'rejected'), payload, reminder };
}

function modifyCard(tx, space, owner, id, input, action) {
    require(__hooks + '/location.js').validateId(id);
    const message = tx.findRecordsByFilter('messages', 'id = {:id} && space = {:space}', '', 1, 0, { id, space })[0];
    if (!message && action === 'send') return sendNewCard(tx, space, owner, id, input);
    if (!message || message.getString('kind') !== 'period') throw new NotFoundError();
    if (action === 'send' && message.getString('owner') !== owner) throw new ForbiddenError();
    let state = message.getString('periodState');
    if (state === 'revoked' || message.getBool('recalled')) return { state: 'revoked' };

    const card = tx.findRecordById(cards, id);
    const kind = card.getString('kind');
    const profileId = card.getString('profile');
    const profile = profileId ? tx.findRecordById(profiles, profileId) : null;
    if (kind !== 'invite' && kind !== 'setup' &&
        (!shared(profile) || profile.getInt('epoch') !== card.getInt('epoch'))) return { state: 'revoked' };
    let payload = JSON.parse(card.getString('payload'));
    if (kind === 'quiz' && state === 'waiting' &&
        JSON.stringify(quizAnswers(tx, profile)) !== JSON.stringify(payload.answers)) {
        if (action !== 'view') finishCard(tx, message, card, 'revoked');
        return { state: 'revoked' };
    }
    if (kind === 'performance' && state === 'waiting' && !profile.getBool('allowPerformance')) return { state: 'revoked' };
    if (kind === 'setup' && (state === 'waiting' || state === 'submitted') && profileOf(tx, message.getString('owner'))) {
        return { state: 'revoked' };
    }
    let reminder;
    if (action === 'respond') ({ state, payload, reminder } = respondCard(tx, space, owner, message, card, profile, input, payload, state, kind));
    const received = message.getString('owner') !== owner;
    return { state, kind, payload: publicPayload(kind, payload, received), reminder,
        receipt: kind === 'quiz' ? payload.receipt : undefined,
        actionable: kind === 'invite' ? state === 'shared' && received && tx.findRecordById('members', owner).getString('gender') === 'female' && !profileOf(tx, owner) : card.getString('pendingFor') === owner };
}

function calendarDates(app, owner, profile) {
    if (!profile) return null;
    const periods = own(app, entries, owner, '-start');
    const { next, active } = status(profile, periods);
    const now = today();
    const pendingStart = active ? dateAt(midnight(periods[0].getString('start')) + dayMillis) : '';
    return {
        ...(pendingStart && pendingStart <= now ? { pending: { start: pendingStart, end: now } } : {}),
        actual: periods.map((row) => {
            const start = row.getString('start');
            return { start, end: row.getString('end') || start };
        }),
        expected: next ? { start: next, end: dateAt(midnight(next) + (estimatedDuration(periods) - 1) * dayMillis) } : null,
    };
}

exports.calendar = (e, update = false) => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const owner = e.auth.id;
    let result;
    e.app.runInTransaction((tx) => {
        const profile = e.auth.getString('gender') === 'female' ? profileOf(tx, owner) : null;
        if (update) {
            const sharing = e.requestInfo().body.sharing;
            if (typeof sharing !== 'boolean') throw new BadRequestError();
            if (sharing && !enabled(profile)) throw new ForbiddenError();
            if (profile && profile.getBool('calendarSharing') !== sharing) {
                profile.set('calendarSharing', sharing);
                tx.save(profile);
            }
        }
        const partner = partnerOf(tx, space, owner);
        const partnerProfile = partner && profileOf(tx, partner.id);
        result = {
            sharing: Boolean(enabled(profile) && profile.getBool('calendarSharing')),
            own: calendarDates(tx, owner, profile),
            partner: partner?.getString('gender') === 'female' && shared(partnerProfile) && partnerProfile.getBool('calendarSharing')
                ? calendarDates(tx, partner.id, partnerProfile) : null,
        };
    });
    e.response.header().set('Cache-Control', 'no-store');
    return e.json(200, result);
};

exports.handle = (e, action = '') => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const owner = e.auth.id;
    const key = e.request.pathValue('key');
    const input = e.requestInfo().body;
    const deleting = e.request.method === 'DELETE';
    let result;
    if (action === 'activity') result = activity(e.app, owner, space, profileOf(e.app, owner));
    else if (!action) result = e.auth.getString('gender') === 'female' ? snapshot(e.app, owner, space) :
        { ...activity(e.app, owner, space, null), profile: null, entries: [], notes: [], intimacy: [], careLetter: true };
    else e.app.runInTransaction((tx) => {
        if (['entry', 'day', 'intimacy', 'sharing', 'settings'].includes(action) &&
            e.auth.getString('gender') !== 'female') throw new ForbiddenError();
        if (action === 'configure') configure(tx, owner, input);
        if (action === 'entry') changeEntry(tx, owner, key, input, deleting, space);
        if (action === 'day') {
            if (!deleting && input.intimacy !== undefined) {
                const detail = input.intimacy;
                if (!detail || typeof detail !== 'object') throw new BadRequestError();
                changeIntimacy(tx, owner, detail.id, { ...detail, day: key }, false);
                if (input.patch !== undefined) changeNote(tx, owner, key, input, false);
            } else changeNote(tx, owner, key, input, deleting);
        }
        if (action === 'intimacy') changeIntimacy(tx, owner, key, input, deleting);
        if (action === 'sharing') sharing(tx, owner, input);
        if (action === 'settings') settings(tx, owner, input);
        if (action === 'prompt') result = claimPrompt(tx, owner, space, input);
        else if (['send', 'view', 'respond'].includes(action)) result = modifyCard(tx, space, owner, key, input, action);
        else result = snapshot(tx, owner, space);
    });
    e.response.header().set('Cache-Control', 'no-store');
    return e.json(200, result);
};
