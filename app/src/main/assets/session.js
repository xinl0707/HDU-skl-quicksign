// Poll this script from the UI thread. The request and its cookies stay in this document.
(function () {
    if (location.origin !== 'https://skl.hdu.edu.cn') return 'skip';
    var previous = window.__quickSignProbe;
    if (previous && Date.now() - previous.start < 12000) {
        if (previous.result) delete window.__quickSignProbe;
        return previous.result || 'pending';
    }
    var state = window.__quickSignProbe = { start: Date.now() };
    var token = '';
    try { token = localStorage.getItem('sessionId') || ''; } catch (_) {}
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
                if (!body || typeof body !== 'object') return 'invalid';
                var target = body.url || (body.data && body.data.url);
                if (response.status === 401 || Number(body.code) === 401) {
                    if (value) return request('');
                    return typeof target === 'string' ? 'login:' + target : 'invalid';
                }
                if (body.success === false || Number(body.code) >= 400) return 'invalid';
                return 'ok';
            });
        });
    }
    request(token).catch(function () { return 'network'; }).then(function (result) {
        clearTimeout(timeout);
        if (!state.result) state.result = result;
    });
    return 'pending';
})()
