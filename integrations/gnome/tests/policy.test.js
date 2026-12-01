import assert from 'node:assert/strict';
import test from 'node:test';
import {APP_EXECUTABLE, APP_EXECUTABLES, PasteController, pasteSymbols, sendChord, validateIdentity}
    from '../companion@nemessixpaste.destroyedteam/policy.js';

const identity = {sender: ':1.42', pid: 123};
const ctrlV = [[65507, true], [118, true], [118, false], [65507, false]];

function fixture() {
    let now = 0;
    let sequence = 0;
    const app = {pid: 123};
    const browser = {pid: 456};
    const state = {allowed: true, focus: browser, target: browser, alive: true, clear: true};
    const events = [];
    const env = {
        now: () => now, newTicket: () => `ticket-${++sequence}`,
        sessionAllowed: () => state.allowed, focus: () => state.focus,
        target: () => state.target, targetAlive: () => state.alive,
        pid: window => window.pid, modifiersClear: () => state.clear,
        send: (key, down) => events.push([key, down]),
        sleep: async ms => { now += ms; },
    };
    const controller = new PasteController(env);
    return {controller, env, state, events, app, browser, advance: ms => { now += ms; }};
}

test('only the same-user root-installed executable can call the bridge', () => {
    for (const executable of APP_EXECUTABLES) {
        const valid = {sender: ':1.42', uid: 1000, ownUid: 1000, pid: 123,
            executable, trustedExecutable: true};
        assert.deepEqual(validateIdentity(valid), identity);
    }
    const valid = {sender: ':1.42', uid: 1000, ownUid: 1000, pid: 123,
        executable: APP_EXECUTABLE, trustedExecutable: true};
    for (const change of [{uid: 1001}, {pid: 0}, {pid: '123'}, {trustedExecutable: false},
        {sender: 'com.fake'}, {executable: '/tmp/NemessixPaste'}, {executable: `${APP_EXECUTABLE} (deleted)`}])
        assert.throws(() => validateIdentity({...valid, ...change}));
});

test('no arbitrary key or command mode exists', () => {
    assert.deepEqual(pasteSymbols(0), [65507, 118]);
    assert.deepEqual(pasteSymbols(1), [65507, 65505, 118]);
    for (const value of [2, -1, '0', NaN, 'echo hello', [1, 2]])
        assert.throws(() => pasteSymbols(value));
});

test('stable target receives exactly one chord; a replay cannot paste again', async () => {
    const f = fixture();
    const ticket = f.controller.begin(identity, 0);
    assert.equal(await f.controller.paste(identity, ticket), true);
    assert.deepEqual(f.events, ctrlV);
    await assert.rejects(f.controller.paste(identity, ticket));
    assert.deepEqual(f.events, ctrlV);
});

test('Ctrl+Shift+V is fixed and releases every modifier in reverse order', async () => {
    const f = fixture();
    await f.controller.paste(identity, f.controller.begin(identity, 1));
    assert.deepEqual(f.events, [[65507, true], [65505, true], [118, true],
        [118, false], [65505, false], [65507, false]]);
});

test('invalid sender or PID cannot consume another connection ticket', async () => {
    const f = fixture();
    const ticket = f.controller.begin(identity, 0);
    await assert.rejects(f.controller.paste({...identity, sender: ':1.43'}, ticket));
    await assert.rejects(f.controller.paste({...identity, pid: 124}, ticket));
    assert.equal(await f.controller.paste(identity, ticket), true);
});

for (const condition of ['locked', 'closed', 'focus-changed', 'modifiers-held', 'self-focused', 'expired']) {
    test(`${condition} never receives keys or retries a consumed request`, async () => {
        const f = fixture();
        const ticket = f.controller.begin(identity, 0);
        if (condition === 'locked') f.state.allowed = false;
        if (condition === 'closed') f.state.alive = false;
        if (condition === 'focus-changed') f.state.focus = {pid: 789};
        if (condition === 'modifiers-held') f.state.clear = false;
        if (condition === 'self-focused') f.state.focus = f.app;
        if (condition === 'expired') f.advance(3001);
        await assert.rejects(f.controller.paste(identity, ticket));
        assert.deepEqual(f.events, []);
        f.state.allowed = true;
        f.state.focus = f.browser;
        f.state.clear = true;
        await assert.rejects(f.controller.paste(identity, ticket));
        assert.deepEqual(f.events, []);
    });
}

test('waits for our window and physical modifiers to yield, not just a blind delay', async () => {
    const f = fixture();
    const ticket = f.controller.begin(identity, 0);
    f.state.focus = f.app;
    f.state.clear = false;
    let ticks = 0;
    f.env.sleep = async ms => {
        f.advance(ms);
        if (++ticks === 2) f.state.focus = f.browser;
        if (ticks === 4) f.state.clear = true;
    };
    await f.controller.paste(identity, ticket);
    assert.equal(ticks, 6);
    assert.deepEqual(f.events, ctrlV);
});

test('lock or disable while waiting cancels without stuck modifiers', async () => {
    for (const stop of [f => { f.state.allowed = false; }, f => f.controller.stop()]) {
        const f = fixture();
        const ticket = f.controller.begin(identity, 0);
        f.state.focus = f.app;
        f.env.sleep = async () => stop(f);
        await assert.rejects(f.controller.paste(identity, ticket));
        assert.deepEqual(f.events, []);
    }
});

test('cancel and newer selection invalidate unused tickets', async () => {
    const f = fixture();
    const old = f.controller.begin(identity, 0);
    const current = f.controller.begin(identity, 0);
    await assert.rejects(f.controller.paste(identity, old));
    f.controller.cancel({...identity, sender: ':1.99'}, current);
    f.controller.cancel(identity, current);
    await assert.rejects(f.controller.paste(identity, current));
    assert.deepEqual(f.events, []);
});

test('uncertain failed down and failed up still release all pressed keys without retry', () => {
    for (const failedDown of [true, false]) {
        const events = [];
        assert.throws(() => sendChord([65507, 118], (key, down) => {
            events.push([key, down]);
            if (key === 118 && down === failedDown) throw new Error('injection failed');
        }));
        assert.deepEqual(events, ctrlV);
    }
});

test('begin rejects no target, self target, lock and unsupported mode', () => {
    const f = fixture();
    for (const change of [{target: null}, {target: f.app}, {allowed: false}]) {
        Object.assign(f.state, {target: f.browser, allowed: true}, change);
        assert.throws(() => f.controller.begin(identity, 0));
    }
    Object.assign(f.state, {target: f.browser, allowed: true});
    assert.throws(() => f.controller.begin(identity, 100));
});
