// Poll this script from the UI thread. The request and its cookies stay in this document.
(function () {
    if (location.origin !== 'https://skl.hdu.edu.cn') return 'skip';
    var previous = window.__quickSignProbe;
    // A CAS callback may replace the session while the previous request is in flight.
    var token = '';
    try { token = localStorage.getItem('sessionId') || ''; } catch (_) {}
    if (previous && previous.current() && Date.now() - previous.start < 12000) {
        if (previous.result) delete window.__quickSignProbe;
        return previous.result || 'pending';
    }
    var state = window.__quickSignProbe = {
        start: Date.now(),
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
            return response.json().then(function (body) {
                if (!body || typeof body !== 'object' || Array.isArray(body)) return 'invalid';
                var target = body.url || (body.data && body.data.url);
                if (response.status === 401 || Number(body.code) === 401) {
                    if (value) return request('');
                    if (typeof target !== 'string') return 'invalid';
                    try {
                        var url = new URL(target);
                        if (url.username || url.password ||
                            !['https://cas.hdu.edu.cn', 'https://sso.hdu.edu.cn'].includes(url.origin)) return 'invalid';
                        return 'login:' + url.href;
                    } catch (_) { return 'invalid'; }
                }
                if (body.success === false || Number(body.code) >= 400) return 'invalid';
                const expected = /*expectedUser*/ null;
                const info = body.data === undefined ? body : body.data;
                if (!info || typeof info !== 'object' || Array.isArray(info)) return 'invalid';
                const number = info.studentNo || info.studentNumber || info.xh;
                if (expected && number && String(number).trim() !== expected) return 'mismatch';
                if (!number && !info.id && !info.userId && !info.userid && !info.username && !info.account) return 'invalid';
                return value ? 'ok:token' : 'ok:cookie';
            });
        });
    }
    request(token).catch(function () { return 'network'; }).then(function (result) {
        clearTimeout(timeout);
        if (!state.result) state.result = result;
    });
    return 'pending';
})()
