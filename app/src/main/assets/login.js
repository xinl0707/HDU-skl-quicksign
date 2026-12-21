// Invoked only on the university's authentication origins. Never retain credentials in globals.
(function (user, password, commit) {
    if (location.origin !== 'https://sso.hdu.edu.cn' &&
        location.origin !== 'https://cas.hdu.edu.cn') return 'manual';
    function visible(el) {
        return el.getClientRects().length && getComputedStyle(el).visibility !== 'hidden';
    }
    function find(root, selector, filter) {
        return Array.prototype.find.call(root.querySelectorAll(selector), function (el) {
            return visible(el) && (!filter || filter(el));
        });
    }
    function label(el) {
        return (el.textContent || el.value || '').replace(/\s/g, '');
    }
    // Install before the login page finishes mounting so a real edit always wins.
    if (!window.__quickSignWatching && document.addEventListener) {
        window.__quickSignWatching = true;
        document.addEventListener('input', function (event) {
            if (event.isTrusted && event.target instanceof HTMLInputElement) window.__quickSignEdited = true;
        }, true);
    }
    if (window.__quickSignEdited) return 'edited';
    if (window.__quickSignDone) return 'manual';
    var pw = find(document, 'input[type=password]');
    if (!pw) {
        var tab = find(document, '.van-tab,[role=tab],.tab,ion-segment-button,.login-type,[class*=tab]', function (el) {
            return /^(用户名密码|账号密码|密码登录|账号登录|账号密码登录|用户名密码登录)$/.test(label(el));
        });
        if (tab && !window.__quickSignTab) {
            window.__quickSignTab = true;
            tab.click();
        }
        return 'waiting';
    }
    function safeAction(url) {
        if (!url) return true;
        try {
            var origin = new URL(url, location.href).origin;
            return origin === 'https://cas.hdu.edu.cn' || origin === 'https://sso.hdu.edu.cn';
        } catch (_) { return false; }
    }
    if (pw.form && !safeAction(pw.form.action)) return 'manual';
    var root = pw.form || document;
    var name = find(root, 'input[placeholder*="学工号"],input[placeholder*="证件号"],input[placeholder*="绑定手机"]')
        || find(root, 'input[name=username],#nameInput,input[autocomplete=username],input[placeholder*="学工号"],input[placeholder*="学号"],input[placeholder*="账号"],input[placeholder*="用户名"]')
        || find(root, 'input[type=text],input:not([type])', function (el) {
            return !/code|captcha|验证码/i.test(el.name + el.placeholder);
        });
    if (!name || name.disabled || pw.disabled || name.readOnly || pw.readOnly) return 'waiting';
    if (find(document, '[role=alert],.error-message,.login-error,.van-toast', function (el) {
        return /错误|失败|不正确|锁定|重试|验证码/.test(label(el));
    })) return 'rejected';
    var challenge = find(document, 'input[placeholder*="验证码"],input[autocomplete=one-time-code],input[name*=captcha i],img[src*=captcha i],img[src*=verify i],img[src*=code i]:not([src*=qr i]),input[name*=verify i],[id*=captcha i],[class*=captcha i],iframe[src*=captcha i],[class*=slider-verify],.geetest_panel');
    if (challenge && window.__quickSignFilled) return 'challenge';
    function set(el, value) {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, value);
        ['input', 'change', 'keyup'].forEach(function (type) {
            el.dispatchEvent(new Event(type, { bubbles: true, composed: true }));
        });
        if (el.closest && el.closest('ion-input') && typeof CustomEvent === 'function') {
            el.dispatchEvent(new CustomEvent('ionInput', { bubbles: true, composed: true, detail: {value: value} }));
        }
    }
    if ((name.value && name.value !== user) || (pw.value && pw.value !== password)) return 'manual';
    if (!window.__quickSignFilled || !name.value || !pw.value) {
        if (commit === true && window.__quickSignFilled) return 'waiting';
        if ((window.__quickSignFills || 0) >= 3) return 'unstable';
        window.__quickSignFills = (window.__quickSignFills || 0) + 1;
        if (!name.value) set(name, user);
        if (pw.isConnected !== false && !pw.value) set(pw, password);
        window.__quickSignFilled = true;
        return challenge ? 'challenge' : 'filled';
    }
    // Some forms populate hidden fields inside the click handler. Wait for the
    // visible fields and enabled submit control, never populate hidden fields.
    function loginLabel(el) {
        return /^(登录|立即登录|统一认证登录|登陆|login|signin)$/i.test(label(el)) ||
            (!label(el) && el.type === 'submit' && pw.form);
    }
    var controls = 'button,ion-button,input[type=submit],input[type=button],[role=button],.login-btn,.login-button,.loginBtn,#loginBtn,#submitBtn,a';
    var button = find(root, controls, loginLabel);
    if (!button && pw.form) {
        button = find(document, 'button[form],input[form]', function (el) {
            return el.form === pw.form && loginLabel(el);
        });
    }
    if (!button) button = find(root, 'div[class*=login],span[class*=login]', loginLabel);
    if (button && button.form && button.form !== pw.form) return 'manual';
    if (!button || button.disabled || button.getAttribute('aria-disabled') === 'true' ||
        button.classList.contains('disabled') || button.classList.contains('button-disabled')) return 'waiting';
    if (button.formAction && button.hasAttribute('formaction') &&
        !safeAction(button.formAction)) return 'manual';
    if (button.href && !safeAction(button.href)) return 'manual';
    if (commit !== true) return 'ready';
    window.__quickSignDone = true;
    button.click();
    return 'submitted';
})
