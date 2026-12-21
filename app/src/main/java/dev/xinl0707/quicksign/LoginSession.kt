package dev.xinl0707.quicksign

import android.net.Uri
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebView
import org.json.JSONObject
import org.json.JSONTokener

/** One WebView owns the cookies, storage and redirects. No password or token cache. */
internal class LoginSession(
    private val view: WebView,
    private val credentials: CredentialStore,
    private val message: (String) -> Unit,
    private val manual: () -> Unit,
    private val authenticated: () -> Unit
) {
    companion object {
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
        fun flush() {
            val manager = CookieManager.getInstance()
            Thread { manager.flush() }.start()
        }
    }

    private fun script(name: String) = view.context.assets.open(name).bufferedReader().use { it.readText() }
    private val probe by lazy { script("session.js") }
    private val form by lazy { script("login.js") }
    var verified = false
        private set
    private var generation = 0
    private var busy = false
    private var nextCheck = 0L
    private var attempts = 0
    private var manualOnly = false
    private var submitted = false
    private var redirects = 0
    private var authPages = 0
    private var windowStart = 0L
    private var failures = 0
    private var active = false

    private var revision = credentials.credentialRevision()
    private var autoLogin = credentials.autoLogin()

    fun reset() {
        navigating(null)
        manualOnly = false
        submitted = false
        redirects = 0
        authPages = 0
        failures = 0
    }

    fun pause() {
        active = false
        flush()
    }

    fun resume() {
        active = true
        nextCheck = 0
        val changed = revision != credentials.credentialRevision() || autoLogin != credentials.autoLogin()
        revision = credentials.credentialRevision()
        autoLogin = credentials.autoLogin()
        if (changed && isAuth(view.url) && !credentials.needsSessionReset()) {
            reset()
            view.loadUrl(SignInjector.HOME_URL)
        }
    }

    fun navigating(url: String?) {
        generation++
        busy = false
        verified = false
        nextCheck = 0
        attempts = 0
        if (!isAuth(url)) return
        val now = SystemClock.elapsedRealtime()
        if (now - windowStart > 15000) {
            windowStart = now
            authPages = 0
        }
        if (++authPages > 6) {
            view.stopLoading()
            handOff("认证跳转次数过多，请手动登录")
        }
    }

    private fun handOff(reason: String) {
        manualOnly = true
        message(reason)
        manual()
    }

    fun check() {
        if (!active || busy || SystemClock.elapsedRealtime() < nextCheck) return
        val url = view.url
        when {
            isSite(url) -> evaluate(probe, ::onProbe)
            isAuth(url) && !manualOnly -> {
                if (submitted) return handOff("已提交一次，请查看认证结果或手动完成验证")
                if (!credentials.autoLogin()) return handOff("自动登录已关闭，请手动登录")
                val user = credentials.username()
                val password = credentials.password()
                if (user.isNullOrBlank() || password.isNullOrEmpty()) return handOff("请在设置中保存学号和密码")
                evaluate("$form(${JSONObject.quote(user)},${JSONObject.quote(password)})") { result ->
                    when (result) {
                        "submitted" -> {
                            message("已提交登录，正在等待认证…")
                            nextCheck = SystemClock.elapsedRealtime() + 4000
                        }
                        "challenge" -> handOff("请手动完成验证码或二次验证")
                        "filled" -> message("已填写账号，等待登录按钮就绪…")
                        "waiting" -> if (++attempts >= 9) handOff("登录表单未就绪，请手动登录")
                        else -> handOff("请检查登录表单并手动完成认证")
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
            if (result == "submitted") submitted = true
            if (!active || view.url != url) return@evaluateJavascript
            consume(result ?: "invalid")
        }
    }

    private fun onProbe(result: String) {
        val now = SystemClock.elapsedRealtime()
        when {
            result == "pending" || result == "skip" -> return
            result == "ok" -> {
                nextCheck = now + 300000
                failures = 0
                redirects = 0
                authPages = 0
                submitted = false
                manualOnly = false
                if (!verified) {
                    verified = true
                    flush()
                    authenticated()
                }
            }
            result.startsWith("login:") && isAuth(result.substringAfter(':')) -> {
                verified = false
                if (++redirects > 2) {
                    nextCheck = now + 60000
                    redirects = 0
                    return handOff("认证未完成，请在设置中选择重新登录")
                }
                nextCheck = now + 6000
                message("会话已过期，正在打开数字杭电…")
                view.loadUrl(result.substringAfter(':'))
            }
            else -> {
                nextCheck = now + 3000
                if (++failures >= 2) message("暂时无法确认登录状态，正在重试…")
            }
        }
    }
}
