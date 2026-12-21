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
    if (pw.form && pw.form.action && new URL(pw.form.action, location.href).origin !== location.origin) return 'manual';
    var root = pw.form || document;
    var name = find(root, 'input[name=username],#nameInput,input[autocomplete=username],input[placeholder*="学工号"],input[placeholder*="学号"],input[placeholder*="账号"],input[placeholder*="用户名"]')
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
        ['input', 'change', 'keyup', 'ionInput'].forEach(function (type) {
            el.dispatchEvent(new Event(type, { bubbles: true }));
        });
    }
    if (!window.__quickSignFilled) {
        if ((document.activeElement === pw && pw.value) || (document.activeElement === name && name.value)) return 'manual';
        if ((name.value && name.value !== user) || (pw.value && pw.value !== password)) return 'manual';
        window.__quickSignFilled = true;
        set(name, user);
        set(pw, password);
        return challenge ? 'challenge' : 'filled';
    }
    // Let Angular update the form between polls. Never overwrite a manual edit.
    if (name.value !== user || pw.value !== password) return 'manual';
    var hidden = root.querySelectorAll('input[type=hidden][name=username],input[type=hidden][name=password]');
    if (Array.prototype.some.call(hidden, function (el) { return !el.value; })) return 'waiting';
    var button = find(root, 'button,ion-button,input[type=submit],input[type=button],[role=button],.login-btn,#loginBtn,#submitBtn,a', function (el) {
        return /^(登录|立即登录|统一认证登录|登陆|login|signin)$/i.test(label(el)) ||
            (!label(el) && el.type === 'submit' && pw.form);
    });
    if (!button || button.disabled || button.getAttribute('aria-disabled') === 'true' ||
        button.classList.contains('disabled') || button.classList.contains('button-disabled')) return 'waiting';
    if (button.formAction && button.hasAttribute('formaction') &&
        new URL(button.formAction, location.href).origin !== location.origin) return 'manual';
    if (commit !== true) return 'ready';
    window.__quickSignDone = true;
    button.click();
    return 'submitted';
})
