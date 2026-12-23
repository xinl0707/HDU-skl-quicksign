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

/** The home screen and primary account share the default profile. Other accounts never do. */
internal class AccountPage(
    private val host: MultiAccountActivity,
    val member: AccountMember,
    credentials: CredentialStore
) {
    companion object {
        fun cleanOldProfiles(keep: Set<String>) {
            val store = ProfileStore.getInstance()
            store.allProfileNames.filter {
                (it.startsWith("qs_round_") || it.startsWith("qs_account_")) && it !in keep
            }.forEach { name ->
                // Chromium may still own a recently closed view. Retry on the next round.
                runCatching { store.deleteProfile(name) }
            }
        }
    }
    val id get() = member.id
    private val recovery = LoginRecovery()
    private var locating = false
    private val profile = credentials.browserProfile()
    val view = WebView(host).roundCorners()
    var status by mutableStateOf("正在连接学校…")
        private set
    var ready by mutableStateOf(false)
        private set
    var outcome by mutableStateOf<BatchOutcome?>(null)
        private set
    val finished get() = outcome != null
    private var attempt: SignAttempt? = null
    private var epoch = 0
    private var checking = false
    private var closed = false
    private var active = false
    private var started = SystemClock.elapsedRealtime()
    private var loginError = false
    private var documentReady = false
    private var returnedToForm = false
    private var lastReady = 0L
    private val login = LoginSession(view, credentials,
        message = { if (!closed && attempt == null) status = it },
        manual = { ready = false },
        retry = { if (attempt == null) { loginError = true; ready = false; status = it } },
        authenticated = {
            loginError = false
            DebugLog.info("登录", "当前独立网页的用户信息已验证")
            status = "已登录，正在检查签到页"
        }, isolatedUser = member.user, saveCookies = {
            if (profile == null) LoginSession.flush()
            else LoginSession.flush(WebViewCompat.getProfile(view).cookieManager)
        })

    init {
        try {
            if (profile != null) {
                WebViewCompat.setProfile(view, profile)
                check(WebViewCompat.getProfile(view).name == profile)
            }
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
                override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest) =
                    LoginSession.localCheckPage(req)

                override fun onPageStarted(v: WebView, url: String?, icon: Bitmap?) {
                    if (closed) return
                    epoch++
                    checking = false
                    ready = false
                    locating = false
                    if (attempt != null && LoginSession.isAuth(url)) {
                        allowLateCheck = false
                        finish(BatchOutcome.UNKNOWN, "登录已过期，请核对学校记录")
                    }
                    documentReady = false
                    if (attempt == null) {
                        loginError = false
                        status = when {
                            url == LoginSession.CHECK_URL -> "正在检查已有登录…"
                            LoginSession.isAuth(url) -> "正在加载统一认证页…"
                            else -> "正在加载学校网页…"
                        }
                        login.navigating(url)
                    }
                }
                override fun onPageCommitVisible(v: WebView, url: String) {
                    if (!closed && url.substringBefore('#') == v.url?.substringBefore('#')) documentReady = true
                }
                override fun onPageFinished(v: WebView, url: String) {
                    onPageCommitVisible(v, url)
                }
                override fun onReceivedError(v: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame && !closed && attempt == null && req.url.toString().substringBefore('#') == v.url?.substringBefore('#'))
                        login.failed("无法连接学校网页，请检查网络后刷新")
                }
                override fun onReceivedHttpError(v: WebView, req: WebResourceRequest, response: WebResourceResponse) {
                    if (!closed && attempt == null && req.isForMainFrame && response.statusCode >= 500 &&
                        req.url.toString().substringBefore('#') == v.url?.substringBefore('#')) {
                        login.failed("学校服务暂时不可用（${response.statusCode}），请稍后重试")
                    }
                }
            }
            resume()
            login.open()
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

    private var receipt = RecordRepository(host).Receipt()
    private var checkStarted = 0L
    private var nextProbe = 0L
    private var allowLateCheck = true

    fun reload() {
        if (closed || (attempt != null && outcome?.retryable != true)) return
        recovery.cancel()
        locating = false
        epoch++
        checking = false
        ready = false
        lastReady = 0
        started = SystemClock.elapsedRealtime()
        loginError = false
        attempt = null
        outcome = null
        nextProbe = 0L
        allowLateCheck = true
        receipt = RecordRepository(host).Receipt()
        documentReady = false
        returnedToForm = false
        status = "正在重新打开签到页"
        login.reset()
        if (active) login.resume()
        view.stopLoading()
        login.open()
    }

    val displayStatus get() = when {
        ready || attempt != null || recovery.attempts == 0 -> status
        recovery.exhausted && loginError -> "已刷新 3 次 · $status"
        else -> "自动刷新 ${recovery.attempts}/3 · $status"
    }

    fun tick(viewing: Boolean) {
        if (closed || !active || (finished && outcome != BatchOutcome.UNKNOWN)) return
        val now = SystemClock.elapsedRealtime()
        val current = attempt
        val elapsed = now - (current?.elapsedStart ?: now)
        if (current != null && !finished && elapsed >= 23000) {
            finish(BatchOutcome.UNKNOWN, "未收到确认，请查看学校记录")
            return
        }
        if (current == null) {
            val stalled = loginError || (!ready && now - started >= 25000)
            val permissionMissing = locating && host.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            if (recovery.shouldReload(now, stalled, viewing || login.requiresUser || permissionMissing)) {
                reload()
                return
            }
            if (ready || viewing) started = now
            if (!documentReady) {
                if (!loginError && now - started > 25000) status = "学校网页加载超时，请检查网络后刷新"
                return
            }
            login.check()
            if (!login.verified || !onForm() || now - lastReady > 1800) ready = false
            if (!login.verified || loginError) {
                if (!loginError && !login.requiresUser && now - started > 25000) status = "请打开网页检查登录或完成验证"
                return
            }
            if (!onForm() && !returnedToForm && LoginSession.isSite(view.url) &&
                view.url?.contains("#/sign/") == false) {
                returnedToForm = true
                status = "已登录，正在返回签到页…"
                view.loadUrl(SignInjector.HOME_URL)
                return
            }
        } else if (!LoginSession.isSite(view.url)) {
            if (!finished && (LoginSession.isAuth(view.url) || elapsed >= 20000))
                finish(BatchOutcome.UNKNOWN, "页面已离开签到系统，请核对考勤")
            return
        }
        if (!allowLateCheck || now < nextProbe || !LoginSession.isSite(view.url)) return
        if (checking && now - checkStarted < 1800) return
        checkStarted = now
        checking = true
        val version = ++epoch
        view.evaluateJavascript(SignInjector.JS_DETECT_STATE) { raw ->
            if (closed || version != epoch) return@evaluateJavascript
            checking = false
            if (current !== attempt || !active || !LoginSession.isSite(view.url)) return@evaluateJavascript
            val state = runCatching { JSONObject(JSONTokener(raw).nextValue() as String) }.getOrNull()
            if (current == null) {
                val form = state?.optBoolean("sign") == true
                locating = form && state?.optBoolean("loc") != true
                ready = onForm() && login.verified && !loginError && !locating &&
                    (form || state?.optBoolean("sign2") == true)
                status = when {
                    ready -> { lastReady = SystemClock.elapsedRealtime(); "已就绪" }
                    locating -> "等待定位，请检查精确位置权限"
                    else -> "请查看网页，或重新打开签到页"
                }
                return@evaluateJavascript
            }
            if (finished) nextProbe = now + 1600
            val detail = when {
                state?.optBoolean("signed") == true -> state.optString("detail")
                onForm() -> state?.optString("rejected").orEmpty()
                else -> ""
            }
            val failure = if (onForm()) state?.optString("fillError").orEmpty() else ""
            when (BatchOutcome.resolve(detail, failure, elapsed, finished)) {
                BatchOutcome.SUCCESS -> {
                    val data = Attendance.confirmed(detail) ?: return@evaluateJavascript
                    finish(BatchOutcome.SUCCESS, "签到成功  " + data.course, data)
                }
                BatchOutcome.REJECTED -> finish(BatchOutcome.REJECTED, Attendance.rejectionMessage(detail))
                BatchOutcome.INCOMPLETE -> finish(BatchOutcome.INCOMPLETE, "网页未填满四位码")
                BatchOutcome.UNKNOWN -> finish(BatchOutcome.UNKNOWN, "未收到确认，请核对网页")
                null -> if (!finished) status = when {
                    detail.isNotBlank() -> "正在核对学校结果"
                    elapsed > 4000 || failure.isNotEmpty() -> "等待确认，可打开网页完成验证"
                    state?.optBoolean("filled") == true -> "已填写，等待学校确认"
                    else -> "正在填写签到码"
                }
            }
        }
    }

    fun submit(code: String, batchId: String, submittedAt: Long) {
        check(attempt == null)
        ready = false
        epoch++
        checking = false
        status = "正在填写签到码"
        attempt = SignAttempt(code, SignRecord.METHOD_MANUAL, submittedAt,
            SystemClock.elapsedRealtime(), note = "多账号 · ${member.recordLabel}", batchId = batchId)
        runCatching { view.evaluateJavascript(SignInjector.jsFillCode(code), null) }
            .onFailure { finish(BatchOutcome.INCOMPLETE, "未能填写，请查看网页") }
    }

    private fun finish(result: BatchOutcome, text: String, data: Attendance? = null) {
        val item = attempt ?: return
        if (finished && (outcome != BatchOutcome.UNKNOWN || result == BatchOutcome.UNKNOWN)) return
        outcome = result
        status = text
        val version = host.packageManager.getPackageInfo(host.packageName, 0).versionName.orEmpty()
        receipt.write(item.record(result.recordStatus, System.currentTimeMillis(), version, data)) {
            host.notice("签到记录写入失败")
        }
    }

    fun close() {
        if (active) pause()
        closed = true
        finish(BatchOutcome.UNKNOWN, "已中断，请核对网页")
        login.navigating(null)
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
    }
}
