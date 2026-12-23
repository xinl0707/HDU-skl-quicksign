package dev.xinl0707.quicksign

import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import org.json.JSONObject
import org.json.JSONTokener

/** One WebView owns the cookies, storage and redirects. The local preflight may restore a verified session for the same student. */
internal class LoginSession(
    private val view: WebView,
    private val credentials: CredentialStore,
    private val message: (String) -> Unit,
    private val manual: () -> Unit,
    private val retry: (String) -> Unit,
    private val authenticated: () -> Unit,
    private val isolatedUser: String? = null,
    private val saveCookies: () -> Unit = { flush() }
) {
    companion object {
        // Probe locally before the SPA can redirect. Only userinfo goes to the server.
        // Cookies stay in the browser profile. A saved session must pass the same identity check.
        const val CHECK_URL = "https://skl.hdu.edu.cn/.quicksign-session-check"
        fun localCheckPage(request: WebResourceRequest): WebResourceResponse? {
            if (!request.isForMainFrame || request.method != "GET" ||
                request.url.toString() != CHECK_URL) return null
            val html = """<!doctype html><meta name="viewport" content="width=device-width">
                <p>正在检查上课啦登录状态，请返回签到面板查看进度。</p>"""
            return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                mapOf("Cache-Control" to "no-store"), html.byteInputStream())
        }

        fun clearPrimary(done: () -> Unit) {
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies {
                flush()
                done()
            }
        }

        private fun host(url: String?): String? {
            val uri = Uri.parse(url ?: "")
            if (uri.scheme != "https" || uri.port !in listOf(-1, 443) || uri.userInfo != null) return null
            return uri.host?.lowercase()
        }
        fun isSite(url: String?) = host(url) == "skl.hdu.edu.cn"
        fun isAuth(url: String?) = when (host(url)) {
            "cas.hdu.edu.cn", "sso.hdu.edu.cn" -> true
            else -> false
        }
        private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
        fun flush(manager: CookieManager = CookieManager.getInstance()) {
            io.execute { runCatching { manager.flush() }.onFailure { DebugLog.warn("登录", "会话写入失败") } }
        }
    }

    private fun script(name: String) = view.context.assets.open(name).bufferedReader().use { it.readText() }
    private val source by lazy { script("session.js") }
    private var probe = ""
    private var preflightProbe = ""
    private var expected: String? = null
    private var sessionEpoch = 0L

    fun open() {
        val page = ++generation
        busy = true
        io.execute {
            val user = isolatedUser ?: credentials.username()
            val epoch = credentials.sessionEpoch()
            val saved = user?.let { credentials.verifiedSession(it) }
            view.post {
                if (page != generation) return@post
                busy = false
                expected = user
                sessionEpoch = epoch
                probe = source.replace("/*expectedUser*/ null", user?.let { JSONObject.quote(it) } ?: "null")
                    .replace("/*remember*/ false", "true")
                preflightProbe = if (saved == null) probe else
                    probe.replace("/*savedSession*/ ''", JSONObject.quote(saved))
                view.loadUrl(CHECK_URL)
            }
        }
    }
    private fun resetPending() = isolatedUser == null && credentials.needsSessionReset()
    private val form by lazy { script("login.js") }
    var verified = false
        private set
    private var generation = 0
    private var busy = false
    private var nextCheck = 0L
    private var attempts = 0
    private var formSince = 0L
    private var needsUser = false
    val requiresUser get() = needsUser || (cycle.submitted && isAuth(view.url))
    private var blankReloaded = false
    private val cycle = LoginCycle(credentials.credentialRevision(), credentials.autoLogin())
    private fun currentCredentials() = cycle.matches(credentials.credentialRevision(), credentials.autoLogin())
    private var redirects = 0
    private var authPages = 0
    private var windowStart = 0L
    private var failures = 0
    private var active = false
    private var blocked = false
    private var lastProbeAt = 0L

    private fun progress(text: String) {
        DebugLog.info("登录", text)
        message(text)
    }

    fun failed(text: String) {
        if (blocked) return
        blocked = true
        verified = false
        generation++
        busy = false
        DebugLog.warn("登录", text)
        retry(text)
    }

    fun reset() {
        // The guide can save credentials while this Activity stays resumed.
        needsUser = false
        cycle.restart(credentials.credentialRevision(), credentials.autoLogin())
        blankReloaded = false
        navigating(null)
        DebugLog.info("登录", "重新检查会话")
        redirects = 0
        authPages = 0
        failures = 0
    }

    fun pause() {
        active = false
        saveCookies()
    }

    fun resume() {
        active = true
        nextCheck = 0
        val changed = !currentCredentials()
        if (changed && (isAuth(view.url) || blocked || cycle.manualOnly || !verified && isSite(view.url)) && !resetPending()) {
            reset()
            open()
        }
    }

    fun navigating(url: String?) {
        generation++
        busy = false
        blocked = false
        lastProbeAt = 0
        verified = false
        if (!cycle.submitted || !isAuth(url)) nextCheck = 0
        attempts = 0
        formSince = 0L
        if (url != CHECK_URL) preflightProbe = ""
        if (isSite(url)) DebugLog.info("登录", "开始加载签到页")
        if (!isAuth(url)) return
        DebugLog.info("登录", "进入数字杭电认证页")
        val now = SystemClock.elapsedRealtime()
        if (now - windowStart > 15000) {
            windowStart = now
            authPages = 0
        }
        if (++authPages > 6) {
            view.stopLoading()
            failed("认证反复跳转，已暂停。请检查网络后重试。")
        }
    }

    private fun handOff(reason: String, canRetry: Boolean = false) {
        needsUser = !canRetry || cycle.submitted
        cycle.manualOnly = true
        DebugLog.warn("登录", reason)
        message(reason)
        manual()
        if (canRetry) retry(reason)
    }

    fun check() {
        if (!active || blocked || busy || resetPending() ||
            SystemClock.elapsedRealtime() < nextCheck) return
        val url = view.url
        when {
            isSite(url) -> {
                if (lastProbeAt == 0L) lastProbeAt = SystemClock.elapsedRealtime()
                evaluate(if (url == CHECK_URL) preflightProbe.ifEmpty { probe } else probe, ::onProbe)
            }
            isAuth(url) && !cycle.manualOnly -> {
                if (!currentCredentials()) {
                    reset()
                    open()
                    return
                }
                if (cycle.submitted) return handOff("已提交登录，请查看认证结果或手动完成验证。", true)
                if (!credentials.autoLogin()) return handOff("自动登录已关闭，请手动登录")
                val now = SystemClock.elapsedRealtime()
                if (formSince == 0L) formSince = now
                if (now - formSince >= 24000) {
                    handOff("认证页加载超时，请检查学校网络或打开网页查看。", true)
                    return
                }
                evaluate("""(function(){
                    if (!document.body || document.readyState === 'loading') return 'loading';
                    if (document.querySelector('input,iframe,button') || document.body.innerText.trim()) return 'content';
                    return window.__quickSignEdited || window.__quickSignFilled ? 'content' : 'blank';
                })()""") { state ->
                    when {
                        state == "content" -> checkForm()
                        state == "blank" && isolatedUser == null && !blankReloaded && now - formSince >= 8000 -> {
                            blankReloaded = true
                            progress("认证页空白，正在重新加载一次…")
                            view.reload()
                        }
                        else -> {
                            if (now - formSince < 1000) progress("正在等待数字杭电认证页加载…")
                            nextCheck = SystemClock.elapsedRealtime() + 500
                        }
                    }
                }
            }
        }
    }

    private fun checkForm() {
        val page = generation
        val origin = view.url
        busy = true
        io.execute {
            val user = credentials.username()
            val password = credentials.password()
            view.post {
                if (page != generation) return@post
                busy = false
                if (!active || origin != view.url || !isAuth(view.url) || cycle.manualOnly ||
                    !currentCredentials() || !credentials.autoLogin()) return@post
                if (user.isNullOrBlank() || password.isNullOrEmpty()) {
                    handOff("请在设置中补全数字杭电账号，或在网页手动登录。")
                    return@post
                }
                val args = "${JSONObject.quote(user)},${JSONObject.quote(password)}"
                evaluate("$form($args, false)") { result ->
                    when (result) {
                        "ready" -> {
                            // Reserve the one click before a fast redirect can invalidate the JS callback.
                            cycle.submitted = true
                            nextCheck = SystemClock.elapsedRealtime() + 12000
                            progress("正在提交登录，请稍候…")
                            evaluate("$form($args, true)") { clicked ->
                                when (clicked) {
                                    "submitted" -> Unit
                                    "waiting", "filled" -> {
                                        cycle.submitted = false
                                        nextCheck = 0
                                        if (++attempts >= 15) handOff("表单仍在刷新，请点重试。", true)
                                    }
                                    "challenge" -> handOff("请在网页完成验证码或二次验证。")
                                    else -> handOff("登录页面已变化，请在网页确认后登录。")
                                }
                            }
                        }
                        "challenge" -> handOff("请在网页完成验证码或二次验证。")
                        "rejected" -> handOff("认证未通过，请核对账号和网页提示。")
                        "filled" -> {
                            attempts = 0
                            progress("账号已填写，等待登录按钮就绪…")
                        }
                        "waiting", "invalid" -> {
                            if (++attempts == 1) progress("正在等待登录表单…")
                            nextCheck = SystemClock.elapsedRealtime() + 500
                        }
                        "edited" -> handOff("已暂停自动填写，请继续手动登录。")
                        "manual" -> handOff("请检查登录表单或手动登录。", true)
                        "unstable" -> handOff("登录页反复清空输入框，请点重试。", true)
                        else -> handOff("无法安全填写当前表单，可重试或手动登录。", true)
                    }
                }
            }
        }
    }

    private fun evaluate(js: String, consume: (String) -> Unit) {
        val page = generation
        val url = view.url
        busy = true
        view.evaluateJavascript(js) { raw ->
            if (page != generation) return@evaluateJavascript
            busy = false
            val result = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull()
            if (!active || view.url != url) return@evaluateJavascript
            consume(result ?: "invalid")
        }
    }

    private fun onProbe(response: String) {
        val user = expected
        val epoch = sessionEpoch
        val result = if (response.startsWith("verified:") && user != null && LoginSession.isSite(view.url)) {
            io.execute {
                runCatching { credentials.rememberSession(user, epoch, response.removePrefix("verified:")) }
                    .onFailure { DebugLog.warn("登录", "无法保存登录状态") }
            }
            "ok:token"
        } else response
        if (result == "mismatch" || result == "expired" || result == "ok:cookie" || result.startsWith("login:")) {
            preflightProbe = ""
            if (credentials.sessionEpoch() == epoch) credentials.forgetSession()
            sessionEpoch = credentials.sessionEpoch()
        }
        val now = SystemClock.elapsedRealtime()
        when {
            result == "pending" || result == "skip" -> {
                if (now - lastProbeAt > 9000) failed("登录状态检查超时，请检查网络后重试。")
                return
            }
            result == "mismatch" -> {
                verified = false
                needsUser = true
                failed("学校返回的学号与所选账号不符，请重新登录")
            }
            result == "ok:token" || result == "ok:cookie" -> {
                val seconds = (now - lastProbeAt) / 1000.0
                lastProbeAt = 0
                val method = if (result == "ok:token") "携带会话令牌" else "仅使用同源 Cookie"
                DebugLog.info("登录", "会话检查通过（$method），耗时 ${"%.2f".format(seconds)} 秒")
                if (view.url == CHECK_URL) {
                    nextCheck = now + 9000
                    progress("已有登录有效，正在打开签到页…")
                    view.loadUrl(SignInjector.HOME_URL)
                    return
                }
                blankReloaded = false
                nextCheck = now + 300000
                val recovered = failures > 0
                failures = 0
                redirects = 0
                authPages = 0
                needsUser = false
                cycle.submitted = false
                cycle.manualOnly = false
                if (!verified || recovered) {
                    verified = true
                    saveCookies()
                    authenticated()
                }
            }
            result == "expired" && view.url == CHECK_URL -> {
                // Some versions return a bare 401. Let the site obtain its own CAS URL.
                nextCheck = now + 9000
                view.loadUrl(SignInjector.HOME_URL)
            }
            result.startsWith("login:") && isAuth(result.substringAfter(':')) -> {
                verified = false
                if (++redirects > 2) {
                    nextCheck = now + 60000
                    redirects = 0
                    return failed("登录状态仍未更新，请在设置中选择「重新登录」。")
                }
                nextCheck = now + 6000
                progress("需要登录，正在打开数字杭电…")
                view.loadUrl(result.substringAfter(':'))
            }
            else -> {
                lastProbeAt = 0
                failures++
                val reason = when (result) {
                    "timeout" -> "登录检查超时"
                    "network" -> "无法连接学校服务"
                    else -> "学校返回的登录信息无法识别"
                }
                verified = false
                if (failures >= 3) return failed("$reason。已保留会话，请稍后重试。")
                nextCheck = now + failures * 2000L
                progress("$reason，${failures * 2} 秒后重试…")
            }
        }
    }
}
