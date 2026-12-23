// Run offline with node --test tests/login.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const asset = name => readFileSync(new URL('../app/src/main/assets/' + name, import.meta.url), 'utf8');
const login = asset('login.js');
const session = asset('session.js');

function page(origin = 'https://sso.hdu.edu.cn') {
    class Input {
        get value() { return this.text || ''; }
        set value(value) { this.text = value; }
        dispatchEvent() {}
        getClientRects() { return [1]; }
    }
    const user = new Input();
    const password = new Input();
    const button = Object.assign(new Input(), {
        classList: { contains: () => false }, textContent: '登 录',
        getAttribute() { return null; }, clicks: 0, click() { this.clicks++; }
    });
    const document = {
        querySelectorAll(selector) {
            if (selector === 'input[type=password]') return [password];
            if (selector.startsWith('input[name=username]')) return [user];
            if (selector.startsWith('button,')) return [button];
            if (selector.includes('one-time-code') && this.challenge) return [new Input()];
            return [];
        }
    };
    const fill = runInNewContext(login, {
        location: { origin }, document, window: {}, Event, URL,
        HTMLInputElement: Input, getComputedStyle: () => ({ visibility: 'visible' })
    });
    return { user, password, button, document, run: (commit = true) => fill('student', 'sample', commit) };
}

test('fill first, wait for enabled button, submit once', () => {
    const p = page();
    assert.equal(p.run(), 'filled');
    assert.equal(p.user.value, 'student');
    assert.equal(p.password.value, 'sample');
    p.button.disabled = true;
    assert.equal(p.run(), 'waiting');
    p.button.disabled = false;
    assert.equal(p.run(false), 'ready');
    assert.equal(p.button.clicks, 0);
    assert.equal(p.run(), 'submitted');
    p.run();
    assert.equal(p.button.clicks, 1);
});

test('never fill on other origins', () => {
    for (const origin of ['http://sso.hdu.edu.cn', 'https://sso.hdu.edu.cn.example.org', 'https://skl.hdu.edu.cn']) {
        const p = page(origin);
        assert.equal(p.run(), 'manual');
        assert.equal(p.password.value, '');
    }
});

test('captcha, cross-origin form and manual edits prevent submission', () => {
    const p = page('https://cas.hdu.edu.cn');
    p.document.challenge = true;
    assert.equal(p.run(), 'challenge');
    assert.equal(p.button.clicks, 0);
    const q = page();
    q.password.form = { action: 'https://example.org/' };
    assert.equal(q.run(), 'manual');
    assert.equal(q.user.value, '');
    const r = page();
    r.run();
    r.user.value = 'other';
    assert.equal(r.run(), 'manual');
    assert.equal(r.user.value, 'other');
    assert.equal(r.button.clicks, 0);
});

async function probe(token, replies, user = null, saved = null) {
    const script = session.replace('/*expectedUser*/ null', JSON.stringify(user))
        .replace("/*savedSession*/ ''", JSON.stringify(saved));
    const calls = [];
    const ctx = {
        window: {}, URL, location: { origin: 'https://skl.hdu.edu.cn' },
        localStorage: { getItem: () => token, setItem: (key, v) => {
            if (key === 'sessionId') token = v;
        }, removeItem: key => {
            if (key === 'sessionId') token = '';
        } }, setTimeout, clearTimeout,
        async fetch(url, options) {
            calls.push(options);
            const [status, body] = replies.shift();
            return { status, json: async () => body };
        }
    };
    if (saved) ctx.location.pathname = '/.quicksign-session-check';
    assert.equal(runInNewContext(script, ctx), 'pending');
    assert.equal(runInNewContext(script, ctx), 'pending');
    await new Promise(resolve => setImmediate(resolve));
    return { result: runInNewContext(script, ctx), calls, token };
}

test('reuse session and keep token intact, only one in-flight request', async () => {
    const { result, calls } = await probe('00123', [[200, {id: 10}]]);
    assert.equal(result, 'ok:token');
    assert.equal(calls.length, 1);
    assert.equal(calls[0].credentials, 'same-origin');
    assert.equal(calls[0].headers['X-Auth-Token'], '00123');
});

test('stale token falls back to cookie only', async () => {
    const { result, calls } = await probe('old', [[401, {}], [200, {id: 10}]]);
    assert.equal(result, 'ok:cookie');
    assert.equal(calls.length, 2);
    assert.equal(calls[1].headers['X-Auth-Token'], undefined);
});

test('expired session, service errors and HTML are distinct', async () => {
    const url = 'https://cas.hdu.edu.cn/login';
    for (const body of [{ url }, { data: { url } }]) {
        assert.equal((await probe('', [[401, body]])).result, 'login:' + url);
    }
    assert.equal((await probe('', [[503, {}]])).result, 'network');
    assert.equal((await probe('', [[200, '<html>']])).result, 'invalid');
});

test('an untrusted redirect never leaves the probe', async () => {
    for (const url of ['http://cas.hdu.edu.cn/', 'https://sso.hdu.edu.cn.example.org/', 'https://guest@sso.hdu.edu.cn/', 'javascript:void(0)']) {
        assert.equal((await probe('', [[401, { url }]])).result, 'invalid');
    }
});

test('a changed session discards the old unauthorized response', async () => {
    let token = '';
    let finish;
    const ctx = {
        window: {}, URL, location: { origin: 'https://skl.hdu.edu.cn' },
        localStorage: { getItem: () => token }, setTimeout, clearTimeout,
        fetch: () => new Promise(resolve => { finish = resolve; })
    };
    assert.equal(runInNewContext(session, ctx), 'pending');
    finish({ status: 401, json: async () => ({ url: 'https://cas.hdu.edu.cn/login' }) });
    await new Promise(resolve => setImmediate(resolve));
    token = 'new';
    assert.equal(runInNewContext(session, ctx), 'pending');
    finish({ status: 200, json: async () => ({ data: {id: 10} }) });
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(runInNewContext(session, ctx), 'ok:token');
});

test('a challenge appearing between preparation and click prevents submission', () => {
    const p = page();
    p.run(false);
    assert.equal(p.run(false), 'ready');
    p.document.challenge = true;
    assert.equal(p.run(true), 'challenge');
    assert.equal(p.button.clicks, 0);
});

test('a timeout can be consumed without a second in-flight request', () => {
    let expire;
    const ctx = {
        window: {}, URL, location: { origin: 'https://skl.hdu.edu.cn' },
        localStorage: { getItem: () => '' }, setTimeout: fn => { expire = fn; }, clearTimeout,
        fetch: () => new Promise(() => {})
    };
    assert.equal(runInNewContext(session, ctx), 'pending');
    expire();
    assert.equal(runInNewContext(session, ctx), 'timeout');
});

test('API-level rejection on HTTP 200 still requires authentication', async () => {
    const url = 'https://sso.hdu.edu.cn/login';
    const result = await probe('expired', [[200, { code: 401 }], [200, { code: 401, data: { url } }]]);
    assert.equal(result.result, 'login:' + url);
    assert.equal(result.calls.length, 2);
});

test('independent profiles reject a conflicting school number', async () => {
    const student = {data: {studentNo: "1001"}};
    const [a, b] = await Promise.all([
        probe('one', [[200, student]], '1001'),
        probe('two', [[200, student]], '1002')
    ]);
    assert.equal(a.result, 'ok:token');
    assert.equal(b.result, 'mismatch');
});

test('HTTP 200 without user data does not prove login', async () => {
    for (const body of [{}, {data:null}, {success:true}, {data:[]}, {msg:'认证中'}])
        assert.equal((await probe('', [[200, body]])).result, 'invalid')
})

test('discard only a rejected token with a verified cookie replacement', async () => {
    assert.equal((await probe('old', [[401, {}], [200, {id: 1}]])).token, '');
    assert.equal((await probe('valid', [[200, {id: 1}]])).token, 'valid');
    for (const reply of [[503, {}], [200, {xh: 'other'}], [200, {}], [401, {}]]) {
        assert.equal((await probe('old', [[401, {}], reply], 'user')).token, 'old');
    }
});

test('bare 401 has no external redirect and is distinct from a service failure', async () => {
    assert.equal((await probe('', [[401, {}]])).result, 'expired');
    assert.equal((await probe('valid', [[502, {}]])).result, 'network');
});

test('SKL top-level id, not classNo or userName, identifies an eight-digit student login', async () => {
    const user = '10000001';
    const other = '10000002';
    const response = { id: user, classNo: other, userName: 'student' };
    assert.equal((await probe('valid', [[200, response]], user)).result, 'ok:token');
    assert.equal((await probe('valid', [[200, response]], other)).result, 'mismatch');
    assert.equal((await probe('', [[200, {data: {id: 10000001}}]], user)).result, 'ok:cookie');
    assert.equal((await probe('', [[200, {username: 'unknown'}]], user)).result, 'invalid');
    const stale = await probe('stale', [[401, {}], [200, response]], other);
    assert.equal(stale.result, 'mismatch');
    assert.equal(stale.token, 'stale');
});

test('restore only a server-verified session for the same student on preflight', async () => {
    const user = '10000001';
    const restored = await probe('', [[200, {id:user}]], user, 'cached');
    assert.equal(restored.token, 'cached');
    assert.equal(restored.calls[0].headers['X-Auth-Token'], 'cached');
    for (const reply of [[200, {id:'10000002'}], [503, {}], [200, {}]]) {
        assert.equal((await probe('', [reply], user, 'cached')).token, '');
    }
    assert.equal((await probe('', [[401, {}], [401, {}]], user, 'old')).token, '');
    const active = await probe('live', [[200, {id:user}]], user, 'cached');
    assert.equal(active.token, 'live');
    assert.equal(active.calls[0].headers['X-Auth-Token'], 'live');
});
