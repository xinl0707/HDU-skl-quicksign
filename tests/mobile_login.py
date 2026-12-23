"""Offline Chromium integration test. Run from project root with Python Playwright and Chromium."""
from pathlib import Path
from shutil import which
from playwright.sync_api import sync_playwright

SCRIPT = Path("app/src/main/assets/login.js").read_text()
PAGE = """<!doctype html><meta charset="utf-8">
<div class="tab">用户名密码</div><div class="tab">短信验证码</div>
<form>
<input placeholder="请输入学工号/绑定手机/证件号">
<input type="password" placeholder="请输入密码">
<button disabled>登 录</button>
</form>
<script>
window.clicks = 0;
document.addEventListener('input', () => {
    document.querySelector('button').disabled =
        !Array.from(document.querySelectorAll('form input')).every(x => x.value);
});
document.addEventListener('submit', e => { e.preventDefault(); clicks++ });
</script>"""

with sync_playwright() as api:
    browser = api.chromium.launch(executable_path=which("chromium"))
    page = browser.new_page(viewport={"width": 393, "height": 850})
    page.route("**/*", lambda route: route.fulfill(content_type="text/html; charset=utf-8", body=PAGE))
    page.goto("https://sso.hdu.edu.cn/login")

    def run(commit=False):
        flag = "true" if commit else "false"
        return page.evaluate(SCRIPT + "('student','sample'," + flag + ")")

    def redraw():
        page.evaluate("document.querySelector('form').outerHTML = document.querySelector('form').outerHTML")

    assert run() == "filled"
    redraw()
    assert run() == "filled"
    assert page.get_by_placeholder("请输入学工号/绑定手机/证件号").input_value() == "student"
    assert page.get_by_placeholder("请输入密码").input_value() == "sample"
    assert run() == "ready"
    assert run(True) == "submitted"
    run(True)
    assert page.evaluate("clicks") == 1

    page.reload()
    assert run() == "filled"
    page.get_by_placeholder("请输入密码").fill("")
    page.locator("input[type=password]").blur()
    assert run() == "edited"
    assert page.get_by_placeholder("请输入密码").input_value() == ""
    assert page.evaluate("clicks") == 0

    page.reload()
    for _ in range(3):
        assert run() == "filled"
        redraw()
    assert run() == "unstable"
    assert page.evaluate("clicks") == 0

    page.reload()
    assert run() == "filled"
    assert run() == "ready"
    page.evaluate("""document.body.insertAdjacentHTML('beforeend', '<input placeholder="验证码">')""")
    assert run(True) == "challenge"
    assert page.evaluate("clicks") == 0
    # A redraw with autofocus should not be treated as a manual edit.
    page.reload()
    assert run() == "filled"
    redraw()
    page.locator("input").first.focus()
    assert run() == "filled"
    assert run() == "ready"
    page.evaluate("""() => {
        const form = document.querySelector('form')
        form.id = "account"
        form.insertAdjacentHTML('beforeend','<input type=hidden name=username><input type=hidden name=password>')
        const button = form.querySelector('button')
        document.body.append(button)
        button.setAttribute('form', 'account')
        button.disabled = true
    }""")
    assert run() == "waiting"
    page.evaluate("document.querySelector('button').disabled = false")
    assert run() == "ready"
    assert run(True) == "submitted"
    assert page.evaluate("clicks") == 1

    # Fresh browsing context, as after clearing app browser data.
    page.close()
    page = browser.new_page(viewport={"width": 393, "height": 850})
    page.route("**/*", lambda r: r.fulfill(content_type="text/html; charset=utf-8", body=PAGE))
    page.goto("https://sso.hdu.edu.cn/login")
    assert run() == "filled"
    assert run() == "ready"
    assert run(True) == "submitted"
    run(True)
    assert page.evaluate("clicks") == 1
    browser.close()
    print("Chromium mobile form scenarios passed")
