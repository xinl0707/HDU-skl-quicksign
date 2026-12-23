// Cookies stay in the profile. Only an identity-verified student session can be restored.
(function () {
    if (location.origin !== 'https://skl.hdu.edu.cn') return 'skip';
    const expected = /*expectedUser*/ null;
    const studentLogin = expected && /^\d{8}$/.test(expected);
    const preflight = location.pathname === '/.quicksign-session-check';
    var previous = window.__quickSignProbe;
    // A CAS callback may replace the session while the previous request is in flight.
    var token = '';
    try { token = localStorage.getItem('sessionId') || ''; } catch (_) {}
    if (previous && previous.current() && Date.now() - previous.start < 12000) {
        if (previous.result) delete window.__quickSignProbe;
        // Only discard a rejected token after a successful, identity-checked cookie retry.
        if (previous.result === 'ok:cookie' && token) {
            try { localStorage.removeItem('sessionId'); } catch (_) {}
        }
        if (previous.result === 'ok:token' && studentLogin) {
            if (!token && previous.restored && preflight) {
                // Do not overwrite a live token or write anything until userinfo matches.
                try { localStorage.setItem('sessionId', previous.restored); }
                catch (_) { return 'invalid'; }
            }
            if (!preflight && token && /*remember*/ false) return 'verified:' + token;
        }
        return previous.result || 'pending';
    }
    var state = window.__quickSignProbe = {
        start: Date.now(),
        restored: preflight && studentLogin && !token ? (/*savedSession*/ '') : '',
        current: function () {
            try { return (localStorage.getItem('sessionId') || '') === token; }
            catch (_) { return !token; }
        }
    };
    var controller = typeof AbortController === 'function' ? new AbortController() : null;
    var timeout = setTimeout(function () {
        state.result = 'timeout';
        if (controller) controller.abort();
    }, 6000);
    function request(value) {
        return fetch('/api/userinfo?type=&index=&t=' + Date.now(), {
            credentials: 'same-origin', cache: 'no-store', redirect: 'error',
            signal: controller ? controller.signal : undefined,
            headers: value ? { 'X-Auth-Token': value } : {}
        }).then(function (response) {
            if (state.result) return;
            if (response.status === 401 && value) return request('');
            if (response.status !== 200 && response.status !== 401) return 'network';
            return response.json().catch(function () { return null; }).then(function (body) {
                if (response.status === 401 && !body) return 'expired';
                if (!body || typeof body !== 'object' || Array.isArray(body)) return 'invalid';
                var target = body.url || (body.data && body.data.url);
                if (response.status === 401 || Number(body.code) === 401) {
                    if (value) return request('');
                    if (target == null) return 'expired';
                    if (typeof target !== 'string') return 'invalid';
                    try {
                        var url = new URL(target);
                        if (url.username || url.password ||
                            !['https://cas.hdu.edu.cn', 'https://sso.hdu.edu.cn'].includes(url.origin)) return 'invalid';
                        return 'login:' + url.href;
                    } catch (_) { return 'invalid'; }
                }
                if (body.success === false || Number(body.code) >= 400) return 'invalid';
                const info = body.data === undefined ? body : body.data;
                if (!info || typeof info !== 'object' || Array.isArray(info)) return 'invalid';
                // SKL returns the student number as top-level id. Do not confuse classNo
                // or a display name with an identity, or compare a phone login to an id.
                const number = info.studentNo || info.studentNumber || info.xh;
                const identity = number || (studentLogin ? info.id : null);
                if (studentLogin && !identity) return 'invalid';
                if (expected && identity && String(identity).trim() !== expected) return 'mismatch';
                if (!number && !info.id && !info.userId && !info.userid && !info.username && !info.account) return 'invalid';
                return value ? 'ok:token' : 'ok:cookie';
            });
        });
    }
    request(token || state.restored).catch(function () { return 'network'; }).then(function (result) {
        clearTimeout(timeout);
        if (!state.result) state.result = result;
    });
    return 'pending';
})()
