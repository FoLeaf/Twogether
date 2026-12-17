const prompts = [
    '最近哪一件小事让你想起我？',
    '哪个共同经历是你想再过一遍的？',
    '如果有一个空闲下午，你想和我怎么过？',
    '你希望我们一起养成哪个习惯？',
    '你想带我去哪个对你有意义的地方？',
    '最近什么时候你觉得有我陪着真好？',
    '如果写一张给明年我们的明信片，你会写什么？',
    '你希望我在你忙的时候怎么关心你？',
    '有什么很想和我一起学的事？',
    '哪首歌最能代表你最近的心情？',
    '你觉得我们最有默契的是哪件事？',
    '你想为下一个纪念日留下什么？',
].map((text, index) => ({ id: index + 1, text }));
const collection = 'question_rounds';

function prompt({ question: id, customQuestion }) {
    if (customQuestion !== undefined) {
        const text = typeof customQuestion === 'string' ? customQuestion.trim() : '';
        if (id !== undefined || !text || Array.from(text).length > 200) throw new BadRequestError('Invalid custom question.');
        return text;
    }
    const question = prompts.find(item => item.id === id);
    if (!question) throw new BadRequestError('Unknown question.');
    return question.text;
}

function scopedRows(app, space, owner, state = '') {
    const filter = 'space = {:space} && (initiator = {:owner} || recipient = {:owner})';
    return app.findRecordsByFilter(collection, state ? filter + ' && state = {:state}' : filter, '-created,-id', 0, 0,
        state ? { space, owner, state } : { space, owner });
}

function summarize(row, owner) {
    const mine = row.getString('initiator') === owner;
    const state = row.getString('state');
    const answer = row.getString(mine ? 'first' : 'second');
    const result = { id: row.id, question: row.getString('question'), mine, state, answer, created: row.getString('created') };
    if (state === 'shared') {
        result.partnerAnswer = row.getString(mine ? 'second' : 'first');
    } else if (state === 'waiting') {
        result.canChange = mine && !row.getString('first') && !row.getString('second');
        result.partnerAnswered = Boolean(row.getString(mine ? 'second' : 'first'));
    }
    return result;
}

function snapshot(app, space, owner) {
    const rows = scopedRows(app, space, owner);
    const waiting = rows.find(row => row.getString('state') === 'waiting');
    const states = (state) => rows.filter(row => row.getString('state') === state).map(row => summarize(row, owner));
    return {
        questions: prompts, active: waiting ? summarize(waiting, owner) : null,
        history: states('shared'), private: states('hidden').filter(row => row.answer),
    };
}

function act(tx, space, owner, id, action, input) {
    const row = tx.findRecordsByFilter(collection, 'id = {:id} && space = {:space}', '', 1, 0, { id, space })[0];
    if (!row && action === 'start') {
        if (scopedRows(tx, space, owner, 'waiting').length) throw new ApiError(409, 'A round is waiting.');
        const partner = tx.findRecordsByFilter('members', 'space = {:space} && id != {:owner} && mustChange = false',
            '', 1, 0, { space, owner })[0];
        if (!partner) throw new BadRequestError('Partner unavailable.');
        const record = new Record(tx.findCollectionByNameOrId(collection));
        record.id = id;
        record.set('space', space);
        record.set('initiator', owner);
        record.set('recipient', partner.id);
        record.set('question', prompt(input));
        record.set('state', 'waiting');
        tx.save(record);
        return;
    }
    if (!row) throw new NotFoundError();
    const mine = row.getString('initiator') === owner;
    if (!mine && row.getString('recipient') !== owner) throw new ForbiddenError();
    const state = row.getString('state');
    const column = mine ? 'first' : 'second';
    if (action === 'start') {
        if (!mine) throw new ForbiddenError();
        return;
    }
    if (action === 'change') {
        if (!mine) throw new ForbiddenError();
        if (state !== 'waiting' || row.getString('first') || row.getString('second')) throw new ApiError(409, 'Question is locked.');
        row.set('question', prompt(input));
    }
    if (action === 'answer') {
        if (state !== 'waiting' || row.getString(column)) {
            if (row.getString(column) && row.getString(column) === input.answer) return;
            throw new ApiError(409, 'Answer already submitted or round closed.');
        }
        if (input.question !== row.getString('question')) throw new ApiError(409, 'Question changed.');
        if (typeof input.answer !== 'string' || !input.answer.trim() || input.answer.length > 4000) throw new BadRequestError();
        row.set(column, input.answer.trim());
        if (row.getString('first') && row.getString('second')) row.set('state', 'shared');
    }
    if (action === 'withdraw') {
        if (state === 'waiting') {
            row.set('first', '');
            row.set('second', '');
        } else row.set(column, '');
        row.set('state', 'hidden');
    }
    tx.save(row);
}

exports.handle = (e, action = '') => {
    const space = require(__hooks + '/records.js').requireMember(e);
    const owner = e.auth.id;
    let result;
    e.app.runInTransaction(tx => {
        if (action === 'export') {
            result = { items: scopedRows(tx, space, owner, 'shared').map(row => ({
                id: row.id, question: row.getString('question'), created: row.getString('created'),
                answers: [{ member: row.getString('initiator'), text: row.getString('first') },
                    { member: row.getString('recipient'), text: row.getString('second') }],
            })) };
        } else {
            if (action) {
                const id = e.request.pathValue('id');
                require(__hooks + '/location.js').validateId(id);
                act(tx, space, owner, id, action, e.requestInfo().body);
            }
            result = snapshot(tx, space, owner);
        }
    });
    e.response.header().set('Cache-Control', 'no-store');
    return e.json(200, result);
};
