package dev.xinl0707.quicksign

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.webkit.*
import androidx.compose.runtime.*
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/** A temporary browser profile is never assigned to another login, even after a crash. */
internal class AccountPage(
    private val host: MultiAccountActivity,
    val id: String,
    val label: String,
    user: String, credentials: CredentialStore
) {
    companion object {
        const val PREFIX = "qs_round_"
        fun cleanOldProfiles() {
            val store = ProfileStore.getInstance()
            store.allProfileNames.filter { it.startsWith(PREFIX) }.forEach {
                runCatching { store.deleteProfile(it) }
            }
        }
    }
    private val profile = PREFIX + UUID.randomUUID()
    val view = WebView(host)
    var status by mutableStateOf("正在连接学校…")
        private set
    var ready by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    private var attempt: SignAttempt? = null
    private var epoch = 0
    private var checking = false
    private var closed = false
    private var active = false
    private val started = SystemClock.elapsedRealtime()
    private var loginError = false
    private var lastReady = 0L
    private val login = LoginSession(view, credentials,
        message = { if (!closed && attempt == null) status = it },
        manual = { ready = false },
        retry = { if (attempt == null) { loginError = true; ready = false; status = it } },
        authenticated = { status = "已登录，正在检查签到页" }, isolatedUser = user)

    init {
        try {
            WebViewCompat.setProfile(view, profile)
            check(WebViewCompat.getProfile(view).name == profile)
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
            }
            view.webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                    val allowed = host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
                    callback.invoke(origin, active && LoginSession.isSite(origin) &&
                        LoginSession.isSite(view.url) && allowed, false)
                }
            }
            view.webViewClient = object : WebViewClient() {
                override fun onPageStarted(v: WebView, url: String?, icon: Bitmap?) {
                    if (closed) return
                    epoch++
                    checking = false
                    ready = false
                    if (attempt == null) { loginError = false; login.navigating(url) }
                }
                override fun onReceivedError(v: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame && !closed && attempt == null) login.failed("连接失败，请重新登录")
                }
            }
            resume()
            view.loadUrl(SignInjector.HOME_URL)
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun resume() {
        active = true
        view.onResume()
        if (attempt == null) login.resume()
    }

    fun pause() {
        active = false
        ready = false
        epoch++
        checking = false
        login.pause()
        view.onPause()
    }

    fun canSubmit() = active && !closed && ready && attempt == null && login.verified &&
        SystemClock.elapsedRealtime() - lastReady < 1800 && onForm()

    private fun onForm() = LoginSession.isSite(view.url) &&
        view.url?.substringAfter('#', "")?.substringBefore('?') == "/sign/in"

    fun tick() {
        if (closed || !active || finished) return
        val now = SystemClock.elapsedRealtime()
        val current = attempt
        if (current != null && now - current.elapsedStart >= 20000) {
            finish(SignRecord.STATUS_INVALID, "未收到确认，请核对网页")
            return
        }
        if (current == null) {
            login.check()
            if (!login.verified || !onForm() || now - lastReady > 1800) ready = false
            if (!login.verified) {
                if (!loginError && now - started > 25000) status = "请打开网页检查登录或完成验证"
                return
            }
        }
        if (checking || !LoginSession.isSite(view.url)) return
        checking = true
        val version = epoch
        view.evaluateJavascript(SignInjector.JS_DETECT_STATE) { raw ->
            if (closed || version != epoch || finished) return@evaluateJavascript
            checking = false
            if (current !== attempt || !active || !LoginSession.isSite(view.url)) return@evaluateJavascript
            val state = runCatching { JSONObject(JSONTokener(raw).nextValue() as String) }.getOrNull()
            if (current == null) {
                val form = state?.optBoolean("sign") == true
                val locating = form && !state!!.optBoolean("loc")
                ready = onForm() && login.verified && !locating && (form || state?.optBoolean("sign2") == true)
                status = when {
                    ready -> { lastReady = SystemClock.elapsedRealtime(); "签到就绪" }
                    locating -> "等待定位，请检查精确位置权限"
                    else -> "请打开网页核对签到页面"
                }
            } else if (state?.optBoolean("signed") == true) {
                val detail = state.optString("detail")
                val data = Attendance.confirmed(detail)
                when {
                    Attendance.rejected(detail) -> finish(SignRecord.STATUS_REJECTED, "学校提示签到失败")
                    data != null -> finish(SignRecord.STATUS_SUCCESS, "签到完成  " + data.course, data)
                    else -> status = "正在核对学校结果"
                }
            } else if (now - current.elapsedStart > 4000) status = "等待结果，可打开网页完成验证"
        }
    }

    fun submit(code: String) {
        ready = false
        status = "正在确认签到码"
        attempt = SignAttempt(code, SignRecord.METHOD_MANUAL, System.currentTimeMillis(),
            SystemClock.elapsedRealtime(), note = "多账号 · $label")
        runCatching { view.evaluateJavascript(SignInjector.jsFillCode(code), null) }
            .onFailure { finish(SignRecord.STATUS_INJECT_FAIL, "未能填写，请查看网页") }
    }

    private fun finish(result: Int, text: String, data: Attendance? = null) {
        val item = attempt ?: return
        if (finished) return
        finished = true
        status = text
        val version = host.packageManager.getPackageInfo(host.packageName, 0).versionName.orEmpty()
        RecordRepository(host).save(item.record(result, System.currentTimeMillis(), version, data)) {
            host.notice("签到记录写入失败")
        }
    }

    fun close() {
        closed = true
        finish(SignRecord.STATUS_INVALID, "已中断，请核对网页")
        login.navigating(null)
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
        runCatching { ProfileStore.getInstance().deleteProfile(profile) }
    }
}
