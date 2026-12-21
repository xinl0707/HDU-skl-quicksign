package dev.xinl0707.quicksign

import androidx.core.view.doOnPreDraw
import android.animation.ValueAnimator
import android.Manifest
import android.annotation.SuppressLint
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 上课啦快捷签到 App 主界面。
 *
 * 结构：全屏 WebView（承载签到站点）+ 状态栏 + 底部控制栏（账号设置 / 手动键盘 / 语音签到）
 * 核心能力：
 *  - 账号密码 Keystore 加密保存，自动登录（含验证码时暂停由用户手动完成）
 *  - 登录过期自动重登（轮询检测登录页，自动填表提交）
 *  - 语音识别 4 位签到码自动输入：MIMO 云端 ASR 转写 + 本地四步算法提取（不调用大模型）
 *  - 手动键盘全屏弹层兜底（打开时先收起网页自带键盘，不叠加遮挡）
 */
class MainActivity : ComponentActivity() {

    companion object {
        private const val POLL_INTERVAL = 700L
        // 免责声明正文见 Disclaimer.TEXT_TEMPLATE（设置页与首次引导共用；占位符 __VER__ 由各调用方替换）
    }

    // 深色模式跟随系统；配色按「界面风格 × 深浅」从 ThemePalette 取（延迟初始化，属性初始化时机早于系统资源绑定）
    private val isNight by lazy { systemNightMode() }

    // 当前已应用的主题风格（onResume 对比设置值，变化则 recreate）
    private var lastAppliedStyle: String = ThemePalette.STYLE_DEFAULT

    private val palette: ThemePalette.Palette by lazy { ThemePalette.palette(themeStyle(), isNight) }
    private val ACCENT: Int get() = palette.accent
    private val BG: Int get() = palette.bg
    private val CARD: Int get() = palette.card
    private val TEXT: Int get() = palette.text
    private val SUB: Int get() = palette.sub
    private val LIGHT: Int get() = palette.light
    private val KEY_BG: Int get() = palette.keyBg
    private val KEY_TEXT: Int get() = palette.keyText
    private val ACCENT_SOFT: Int get() = palette.accentSoft
    private val INFO_BG: Int get() = palette.infoBg
    private val INFO_LIST_BG: Int get() = palette.infoListBg
    private val DANGER: Int get() = palette.danger
    private val SUCCESS: Int get() = palette.success
    private val HAIRLINE: Int get() = palette.hairline

    private lateinit var webView: WebView
    private var webViewStarted = false   // WebView 是否已开始加载（首次引导流程完成保存后才加载）
    private lateinit var credStore: CredentialStore
    private val records by lazy { RecordRepository(applicationContext) }
    private lateinit var statusText: TextView
    private lateinit var retryLogin: View
    private var loginNotice: String? = null

    // 顶部栏：返回面板按钮（网页显示时可用）+ 设置入口（右上角圆形按钮）
    private lateinit var backPanelBtn: Button

    // 原生签到面板（默认显示，网页隐藏后台加载；需要时点按钮展示网页）
    private lateinit var signPanel: LinearLayout
    private var signPanelWrap: ScrollView? = null   // 面板外层容器（隐藏它网页才真正全屏）
    private lateinit var panelCodeDisplay: LinearLayout   // 四位码槽容器（4 个独立槽）
    private lateinit var codeDigitViews: MutableList<TextView>  // 槽内数字（输入时弹入）
    private lateinit var toggleWebBtn: Button
    private var signPanelShown = false

    // 当前课程显示（杭电助手订阅课表 ICS 解析）
    private lateinit var courseText: TextView
    private lateinit var courseDetailText: TextView
    private lateinit var clockText: TextView
    private var lastLocReqAt = 0L                 // 原生定位请求节流
    // 面板标题：加载中显示"加载中…"，就绪后显示"签到就绪"
    private lateinit var panelTitleText: TextView
    private var locDisplayText: TextView? = null   // 经纬度显示（时间下方，N/S/E/W + 度数）
    private var statusWrap: LinearLayout? = null   // 底部状态栏容器（设置可隐藏）
    private var scheduleCourses: List<ScheduleParser.Course> = emptyList()
    private var loadedSchedule: String? = null
    private var lastScheduleTickAt = 0L

    // 提交状态与结果展示
    private lateinit var rootFrame: FrameLayout
    private lateinit var bigOverlay: FrameLayout
    private lateinit var bigCard: LinearLayout
    private lateinit var bigCodeText: TextView
    private lateinit var submitHint: TextView
    private lateinit var celebration: SignCelebration
    private lateinit var successBadge: View
    private lateinit var successCard: LinearLayout
    private var slowNotice = false
    private var previewActive = false
    private lateinit var successTitle: TextView
    private var codeSubmitting = false

    // 仅在学校详情页明确确认后展示成功结果。
    private var resultOverlay: FrameLayout? = null
    private var resultCourseText: TextView? = null
    private var resultHoursText: TextView? = null
    private var resultRatioText: TextView? = null
    private var resultStatsText: TextView? = null
    private var resultLoadingBar: ProgressBar? = null    // 考勤加载指示（加载中转圈）
    private var signResultShown = false     // 覆盖页显示中
    private var submission: SignAttempt? = null
    private var resultWaiting = false       // 网页已接收输入，正在确认签到结果
    // 版本更新检测：开屏静默检查 GitHub Releases，有更新在设置按钮旁显示红色"更新"徽标
    private var updateBadge: TextView? = null    // 设置旁的更新提示徽标
    private var updateInfo: UpdateInfo? = null   // 检测到的新版本信息
    private var updateChecked = false            // 本次启动是否已检查过（避免 onResume 重复检查）
    // 首次启动引导（免责声明 + 权限 + 进设置），同意一次后不再弹出
    private var guideOverlay: FrameLayout? = null
    private val guideLocation = androidx.compose.runtime.mutableStateOf(false)
    private val guideMic = androidx.compose.runtime.mutableStateOf(false)

    // 签到码无效弹窗：3 秒未跳 detail 弹出（非 toast），后台继续检测 3 秒缓冲，缓冲内成功则切签到成功
    private var invalidOverlay: android.app.Dialog? = null
    private var invalidShown = false
    // 内嵌启动层：品牌色开屏，期间后台并行加载网页/探测登录（不纯等待）
    private lateinit var splashLayer: FrameLayout
    private var splashDismissed = false
    // 签到键盘：签到页加载完成（signReady）前隐藏，显示"加载中"；就绪后才展示
    private var panelKeyGrid: GridLayout? = null
    // 加载动画：键盘未就绪（signReady=false）时显示转圈，就绪后隐藏
    private lateinit var pageProgress: ProgressBar
    private var loadingBar: ProgressBar? = null
    // 定位中加载动画：签到页就绪但定位未拿到时，状态栏显示小转圈
    private var locLoadingBar: ProgressBar? = null

    // 识别信息栏（独立面板，不覆盖网页）：展示 MIMO 识别内容与综合判断
    private lateinit var speechInfoRow: TextView
    private lateinit var speechInfoScroll: ScrollView
    private lateinit var speechInfoList: TextView
    private val speechLog = mutableListOf<String>()
    private var speechLogExpanded = false

    private val handler = Handler(Looper.getMainLooper())
    private var pollRunning = false
    private var pollEpoch = 0
    private var filling = false
    private var signReady = false
    private var prevSigned = false
    private var signPageFirstSeenAt = 0L
    private var lastSignNavAt = 0L        // 回切签到页路由节流
    private var signNavCount = 0          // 回切签到页连续次数（防站点路由拉回造成无限重载）
    private var lastSignNavResetAt = 0L
    private var loginFlowPending = false  // 登录流程进行中（页面经过登录页）；probe ok 后消费并自动切回签到面板
    private var lastReloadAt = 0L
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    private lateinit var login: LoginSession
    private var pageGeneration = 0
    private var documentReady = false

    private var mimoEngine: MiMoSpeechEngine? = null
    private var listening = false
    private var listenPaused = false               // 用户点声波条手动暂停监听；离开主界面再回来自动清除并恢复
    private var isPaused = false                  // 主界面是否在后台（设置页/课表/多任务等）：后台绝不启动麦克风监听
    private var mimoSliceCount = 0  // MIMO 切片序号（识别日志细化）
    private var mimoEpoch = 0L      // 监听代际：每次启动监听 +1，旧代际的回调一律丢弃（防残留识别）
    private var lastAutoListenHintAt = 0L // 自动监听提示去重

    // 声波条（底部双卡下方）：录音状态隐式指示——监听中 7 条波形起伏动画；暂停/未监听静止矮条。
    // 点击临时暂停 / 再点继续；离开界面再回来自动恢复监听
    private var waveBarWrap: LinearLayout? = null
    private val waveBars = mutableListOf<View>()
    private var waveAnim: ValueAnimator? = null
    // 声波条点击反馈的简洁提示（替代 toast：声波条上方一行小字，短暂显示后自动消失）
    private var waveHint: android.widget.TextView? = null
    private val waveHintTask = Runnable {
        // 提示消失动画：淡出 + 上移
        waveHint?.animate()?.alpha(0f)?.translationY(-dp(4).toFloat())?.setDuration(200)
            ?.withEndAction { waveHint?.visibility = View.GONE }?.start()
    }
    // 声波条真实振幅：引擎 onAmplitude 回调写入（0~1），动画循环平滑后驱动 7 根条
    @Volatile
    private var waveLevel = 0f
    private var waveSmooth = 0f
    private val waveHistory = FloatArray(14)   // 近 14 帧振幅历史（条间延迟形成声波流动感）
    private var waveHistPos = 0

    private var manualCode = ""
    private var pendingPanelCode = "" // 网页未就绪时输满的码，就绪后自动补输

    private var lastToastKey = ""
    private var lastToastAt = 0L

    // ------------------------------------------------------------------ 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this) {
            when {
                signResultShown -> dismissSignResultOverlay()
                codeSubmitting -> notice("正在核对结果，请稍候")
                invalidOverlay?.isShowing == true -> dismissInvalidOverlay()
                !signPanelShown && ::webView.isInitialized && webView.canGoBack() &&
                    !LoginSession.isAuth(webView.url) -> webView.goBack()
                !signPanelShown && ::webView.isInitialized -> showSignPanel()
                else -> finish()
            }
        }
        try {
            DebugLog.markSessionStart()   // 登记本次打开时刻：导出日志可筛「几月几日几点几分打开后的全部日志」
            credStore = CredentialStore(this)
            lastAppliedStyle = themeStyle()
            // 首帧窗口背景直接跟随主题品牌色（styles.xml 静态色做不到），
            // 在 setContentView 前设置，消除开屏第一帧与 splash 的品牌色差
            try {
                val palette = ThemePalette.palette(lastAppliedStyle, isNight)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(palette.bg))
            } catch (e: Exception) {}
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // Do not inflate the home screen, WebView or splash during onboarding.
            if (!credStore.disclaimerAccepted() || credStore.pendingGuide() != null) {
                styleSystemBars(isNight)
                rootFrame = FrameLayout(this).apply { setBackgroundColor(BG) }
                setContentView(rootFrame)
                showGuideOverlay()
                return
            }
            buildUi()
            setupWebView()
            showSignPanel()
            webViewStarted = true
            openAccount()
            if (!credStore.autoLogin()) {
                statusText.text = "自动登录已关闭，请在网页登录"
            }
            // 开屏静默检查更新：不阻塞主流程，有更新在设置旁显示红色"更新"徽标，失败显示"检查失败"
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }
            opLog("系统", "App 启动完成，界面就绪（版本 $ver）")
            ready = true
        } catch (e: Exception) {
            DebugLog.error("系统", "启动未完成（${e.javaClass.simpleName}）")
            handler.removeCallbacksAndMessages(null)
            setContentView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(24), dp(24), dp(24))
                addView(TextView(context).apply {
                    text = "启动未完成，请检查 Android 系统 WebView 是否可用。"
                    textSize = 16f
                })
                addView(Button(context).apply {
                    text = "重新启动"
                    setOnClickListener { recreate() }
                })
            })
        }
    }

    private var ready = false

    override fun onResume() {
        super.onResume()
        isPaused = false
        if (!ready) {
            if (guideOverlay != null) updateGuidePermState()
            return
        }
        if (::login.isInitialized) login.resume()
        submission?.let {
            if (android.os.SystemClock.elapsedRealtime() - it.elapsedStart >= 13000) timeoutSign()
        }

        // 界面风格在设置页被切换时，重建界面让新主题生效（WebView 会自动重跑登录流程）
        val nowStyle = themeStyle()
        opLog("界面", "回到主界面（当前主题=$nowStyle，上次应用=$lastAppliedStyle）")

        if (nowStyle != lastAppliedStyle) {
            lastAppliedStyle = nowStyle
            opLog("界面", "检测到主题切换（$nowStyle），重建界面使新主题生效")
            recreate()
            return
        }
        // 回到主界面：用户手动暂停只对当前停留生效——离开界面再回来即自动恢复监听（声波条自动回到录音态）
        listenPaused = false
        // 回到首页键盘面板时才恢复自动监听（其余界面不监听）
        if (signPanelShown && !credStore.needsSessionReset()) maybeAutoListen()
        // 底部状态栏可见性按设置开关刷新（设置页切换后返回生效）
        statusWrap?.visibility = if (credStore.hideStatusBar() && loginNotice == null) View.GONE else View.VISIBLE
        if (credStore.needsSessionReset()) openAccount()
        // 从设置页返回：重新读取课表缓存（设置页导入新课表后立即生效，无需重启 App）
        refreshScheduleFromStore()
        if (webViewStarted) checkUpdateSilent()
        val preview = AnimationPreview.take()
        if (preview == "splash") recreate()
        else if (preview != null && submission == null) runTestOverlay(preview)
    }

    /** Preview only. No injection, navigation or record writes. */
    private fun runTestOverlay(type: String) {
        if (signResultShown || invalidShown || previewActive || submission != null) return
        previewActive = true
        stopListeningQuiet()
        beginCodeFeedback("0826")
        handler.postDelayed({
            if (previewActive) submissionMessage("正在确认签到结果")
        }, 920)
        handler.postDelayed({
            if (!previewActive) return@postDelayed
            endCodeFeedback()
            if (isPaused || isDestroyed) {
                previewActive = false
                return@postDelayed
            }
            if (type == "success") {
                resultCourseText?.text = "示例课程"
                resultHoursText?.text = "旷课学时 0 / 课程总学时 48"
                resultRatioText?.text = "0.00%"
                resultStatsText?.text = "正常 2    请假 0    迟到 0    旷课 0"
                showSignResultOverlay()
            } else {
                previewActive = false
                sheet(if (type == "invalid") "演示 · 签到未成功" else "演示 · 未收到确认",
                    if (type == "invalid") "学校提示签到码无效，请核对后重新输入。" else "网络响应较慢，请先查看学校考勤记录。",
                    primary = "结束演示", cancel = null, attention = true)
            }
        }, 2100)
    }

    /** 重新从本地课表缓存解析并刷新显示（设置页导入/清除后返回主界面调用） */
    private fun refreshScheduleFromStore() {
        val cached = credStore.scheduleCacheIcs()
        if (loadedSchedule == cached) return updateCourseDisplay()
        loadedSchedule = cached
        scheduleCourses = emptyList()
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.Default) { cached?.let(ScheduleParser::parse).orEmpty() }
            if (loadedSchedule == cached) {
                scheduleCourses = parsed
                updateCourseDisplay()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        isPaused = true
        if (!ready) return
        if (::login.isInitialized) login.pause()
        runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(locationListener) }
        lastLocReqAt = 0
        // 离开主界面（设置页/课表/考勤/后台）：立即停止全部监听，任何非键盘界面都不监听
        stopListeningQuiet()
        opLog("监听", "主界面切到后台/其他界面，已停止全部麦克风监听")
    }

    override fun onDestroy() {
        opLog("系统", "主界面销毁，释放 WebView 与全部回调")
        pollRunning = false
        finishSubmission(SignRecord.STATUS_INVALID)
        if (::login.isInitialized) login.navigating(null)
        stopListeningQuiet()
        splashAnimSet?.cancel()
        // 清理全部延迟回调（splash 淡出、轮询链、路由修正延迟等），防泄漏与销毁后回调崩溃
        handler.removeCallbacksAndMessages(null)
        if (::webView.isInitialized) try {
            // WebView 标准释放：先摘回调、清视图、停页面，再 destroy（WebView 不释放会泄漏内存）
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.removeAllViews()
            webView.loadUrl("about:blank")
            webView.destroy()
        } catch (e: Exception) {}
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 界面

    private fun dp(v: Number): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    /** 圆角矩形背景 */
    private fun roundedBg(color: Int, radius: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(color)
        }

    private fun button(label: String, bg: Int, fg: Int, big: Boolean = false, radius: Int = 14): Button {
        val b = Button(this)
        b.text = label
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (big) 16f else 13f)
        b.background = roundedBg(bg, radius)
        b.setTextColor(if (bg == ACCENT) palette.onAccent else fg)
        b.isAllCaps = false
        b.gravity = Gravity.CENTER
        b.minHeight = dp(if (big) 48f else 42f)
        b.setPadding(dp(10), 0, dp(10), 0)
        // 统一按压反馈：按下轻微缩小、松开回弹（不消费事件，不影响点击）
        b.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
            false
        }
        return b
    }

    private fun buildUi() {
        // 最外层用 FrameLayout：主内容 + 大数字浮层（浮层在后，天然覆盖全屏）
        val rootFrame = FrameLayout(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(BG)
        }
        this.rootFrame = rootFrame
        // 启动层立即上屏（首帧即品牌色开屏），主 UI 继续在后台构建、WebView 随后加载
        buildSplashLayer()
        // 状态栏/导航栏配色跟随当前主题风格（edge-to-edge 下内容已避开系统栏）
        styleSystemBars(isNight)

        // 顶部栏：标题 + 返回面板（网页显示时可见）+ 设置入口（右上角圆形按钮）
        backPanelBtn = button("返回", LIGHT, ACCENT)
        backPanelBtn.visibility = View.GONE
        backPanelBtn.setOnClickListener { showSignPanel() }
        val settingsBtn = TextView(this).apply {
            text = "设置"
            textSize = 14f
            setTextColor(palette.onAccent)
            gravity = Gravity.CENTER
            background = roundedBg(ACCENT, 17)
            isClickable = true
            setOnClickListener {
                opLog("界面", "点击右上角设置，打开设置页")
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
        val titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 顶部间距沿用 v3.2.0（紧凑）：不加状态栏额外下推，避免标题离顶部过远
            setPadding(dp(18), dp(8), dp(14), dp(8))
        }
        titleBar.addView(TextView(this).apply {
            text = "上课啦"
            textSize = 23f
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(14, 23, 1, TypedValue.COMPLEX_UNIT_SP)
            setTextColor(TEXT)
            letterSpacing = 0.02f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        titleBar.addView(backPanelBtn, LinearLayout.LayoutParams(dp(64), dp(48)).apply { rightMargin = dp(8) })
        // 更新提示徽标：默认隐藏，开屏静默检测到新版本时显示红色"更新"，检测失败显示灰色"检查失败"
        updateBadge = TextView(this).apply {
            text = "更新"
            textSize = 11f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            background = roundedBg(0xFFE5484D.toInt(), 10)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { onUpdateBadgeClick() }
        }
        titleBar.addView(updateBadge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)
        ).apply { rightMargin = dp(8) })
        titleBar.addView(button("多账号", LIGHT, ACCENT).apply {
            setOnClickListener {
                if (!codeSubmitting && !previewActive)
                    startActivity(Intent(this@MainActivity, MultiAccountActivity::class.java))
            }
        }, LinearLayout.LayoutParams(dp(76), dp(48)).apply { rightMargin = dp(6) })
        titleBar.addView(settingsBtn, LinearLayout.LayoutParams(dp(64), dp(48)))
        root.addView(titleBar)
        pageProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = false
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(HAIRLINE)
            alpha = 0f
        }
        root.addView(pageProgress, LinearLayout.LayoutParams(-1, dp(3)))

        // 原生签到面板：默认显示（网页隐藏后台加载），内置数字键盘直接输码；
        // 输满 4 位自动注入并切回网页显示结果；需要看网页时点「查看网页」
        signPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg(CARD, 22)
            visibility = View.VISIBLE
        }
        panelTitleText = TextView(this).apply {
            text = "正在连接"
            textSize = 24f
            setTextColor(SUB)
            gravity = Gravity.CENTER
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(dp(0), dp(22), dp(0), dp(4))
        }
        signPanel.addView(panelTitleText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 当前时间（精确到秒，每秒刷新）：主强调色加粗，突出"当下时刻"的签到语境
        clockText = TextView(this).apply {
            textSize = 17f
            setTextColor(ACCENT)
            gravity = Gravity.CENTER
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(dp(0), dp(2), dp(0), dp(2))
        }
        signPanel.addView(clockText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 经纬度显示（时间下方，N/S/E/W + 度数，一位小数）
        locDisplayText = TextView(this).apply {
            text = "定位中"
            textSize = 12f
            setTextColor(SUB)
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(0), dp(0), dp(6))
        }
        signPanel.addView(locDisplayText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 当前课程卡片（依据杭电助手订阅课表动态显示；下课后 5 分钟内仍显示该课，防下课点名）
        courseText = TextView(this).apply {
            text = "当前无课"
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            textSize = 18f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(dp(0), dp(8), dp(0), dp(2))
        }
        signPanel.addView(courseText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        courseDetailText = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(SUB)
            gravity = Gravity.CENTER
            setPadding(dp(0), dp(0), dp(0), dp(10))
        }
        signPanel.addView(courseDetailText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // Empty slots intentionally have no placeholder glyph.
        panelCodeDisplay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE   // 签到界面加载完成（signReady）前隐藏，配合键盘区域的加载动画
        }
        codeDigitViews = mutableListOf()
        for (i in 0 until 4) {
            val slot = FrameLayout(this).apply { background = roundedBg(LIGHT, 16) }
            val digit = TextView(this).apply {
                textSize = 42f
                setTextColor(ACCENT)
                gravity = Gravity.CENTER
                includeFontPadding = false   // 去掉字体上下内边距，数字与槽更贴近、视觉更居中
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                visibility = View.INVISIBLE
            }
            slot.addView(digit, FrameLayout.LayoutParams(dp(52), dp(56), Gravity.CENTER))
            codeDigitViews.add(digit)
            panelCodeDisplay.addView(slot, LinearLayout.LayoutParams(dp(58), dp(58)).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        signPanel.addView(panelCodeDisplay, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 键盘容器：加载动画与键盘同位置——签到页未加载完成（signReady=false）时在键盘位置显示转圈动画；
        // 定位等待时也用同一位置显示"定位中"转圈
        val keyWrap = FrameLayout(this)
        loadingBar = ProgressBar(this).apply {
            visibility = View.VISIBLE
        }
        keyWrap.addView(loadingBar, FrameLayout.LayoutParams(
            dp(100), dp(100), Gravity.CENTER
        ))
        locLoadingBar = ProgressBar(this).apply {
            visibility = View.GONE
        }
        keyWrap.addView(locLoadingBar, FrameLayout.LayoutParams(
            dp(100), dp(100), Gravity.CENTER
        ))
        panelKeyGrid = GridLayout(this).apply {
            columnCount = 3
            rowCount = 4
            setPadding(dp(16), dp(6), dp(16), dp(6))
            // 签到界面加载完成（signReady）前不显示键盘：避免未就绪时误输码/误触发
            visibility = View.GONE
        }
        // 数字键盘：清除 + 0 + 退格（0 居中，退格/清除对调：清除在左、退格在右），输满 4 位再注入
        val panelDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "clear", "0", "del")
        for (d in panelDigits) {
            val isDigit = d.length == 1 && d[0].isDigit()
            val b = button(
                when (d) {
                    "del" -> "退格"
                    "clear" -> "清除"
                    else -> d
                },
                if (d == "del" || d == "clear") LIGHT else KEY_BG,
                if (isDigit) KEY_TEXT else TEXT, big = true, radius = 22
            )
            // 数字键大号加粗，退格/清除克制：签到台的主操作是数字
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (isDigit) 28f else 16f)
            b.setTypeface(if (isDigit) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT)
            b.setOnClickListener {
                vibrate()   // 输入数字时紧实短震
                onPanelKey(d)
            }
            val lp = GridLayout.LayoutParams()
            lp.width = 0
            lp.height = dp(if (resources.configuration.screenHeightDp < 720) 50 else 60)
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f)
            lp.setMargins(dp(5), dp(4), dp(5), dp(4))
            panelKeyGrid!!.addView(b, lp)
        }
        keyWrap.addView(panelKeyGrid, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        signPanel.addView(keyWrap, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 底部双卡（同一行、同风格）：左「查看网页」（网页/签到面板切换）、右「查看记录」（签到记录列表）
        val bottomRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        toggleWebBtn = button("查看网页", LIGHT, ACCENT, big = true)
        toggleWebBtn.setOnClickListener { toggleWebView() }
        bottomRow.addView(toggleWebBtn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginEnd = dp(5) })
        val recordsBtn = button("查看记录", LIGHT, ACCENT, big = true)
        recordsBtn.setOnClickListener { startActivity(Intent(this, SignRecordsActivity::class.java)) }
        bottomRow.addView(recordsBtn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginStart = dp(5) })
        signPanel.addView(bottomRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(6); bottomMargin = dp(8) })

        // 声波条：双卡下方，录音状态隐式指示（不显示"正在监听"文字，低调）
        // 监听中 7 条波形起伏动画（强调色）；点击临时暂停（条变灰静止），再点继续；离开界面再回来自动恢复
        val waveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        waveBars.clear()
        (0 until 7).forEach { _ ->
            val bar = View(this).apply {
                background = roundedBg(ACCENT, 100)
                pivotY = dp(14).toFloat()   // 从底部缩放，波形有"立起来"的观感
            }
            waveRow.addView(bar, LinearLayout.LayoutParams(dp(3), dp(14)).apply {
                marginStart = dp(2); marginEnd = dp(2)
            })
            bar.scaleY = 0.25f
            waveBars.add(bar)
        }
        val waveWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(0), dp(2), dp(0), dp(4))
            addView(waveRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(16)
            ))
            setOnClickListener { onWaveBarClick() }
        }
        // 声波条上方的简洁提示（点击暂停/恢复时短暂显示，不打断操作）
        val waveHintTv = android.widget.TextView(this).apply {
            textSize = 11f
            setTextColor(SUB)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        waveWrap.addView(waveHintTv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        waveHint = waveHintTv
        waveBarWrap = waveWrap
        signPanel.addView(waveWrap, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(2) })

        val signPanelWrap = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addView(signPanel, FrameLayout.LayoutParams(-1, -2))
        }
        this.signPanelWrap = signPanelWrap
        root.addView(signPanelWrap, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // WebView（默认隐藏，后台加载；登录/查看结果时显示）
        webView = WebView(this)
        webView.visibility = View.GONE
        root.addView(webView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // 状态栏（圆角卡片）：签到页未就绪时加载动画显示在键盘位置，这里只显示状态文字
        statusText = TextView(this).apply {
            textSize = 13f
            setTextColor(SUB)
            text = "正在检查登录状态…"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val statusBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg(CARD, 16)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            addView(statusText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            retryLogin = button("重试", LIGHT, ACCENT).apply {
                visibility = View.GONE
                setOnClickListener {
                    visibility = View.GONE
                    loginNotice = null
                    webView.stopLoading()
                    openAccount()
                }
            }
            addView(retryLogin, LinearLayout.LayoutParams(dp(72), dp(48)).apply { marginStart = dp(8) })
        }
        val statusWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(0), dp(12), dp(4))
            addView(statusBar)
            // 隐藏首页底部状态显示（设置里可开关，默认不隐藏）
            visibility = if (credStore.hideStatusBar()) View.GONE else View.VISIBLE
        }
        this.statusWrap = statusWrap
        root.addView(statusWrap)

        // 识别信息栏：一行实时显示最新识别内容（MIMO/综合），点按展开全部记录；不遮挡网页。
        // 默认隐藏（设置里可开启"显示主页识别窗口"）
        val showSpeechInfo = credStore.showSpeechInfo()
        speechInfoRow = TextView(this).apply {
            textSize = 11f
            setTextColor(ACCENT)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = roundedBg(INFO_BG, 14)
            text = "识别内容：暂无 · 点按展开"
        }
        val infoWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(0), dp(10), dp(6))
            visibility = if (showSpeechInfo) View.VISIBLE else View.GONE
            addView(speechInfoRow)
        }
        root.addView(infoWrap)
        speechInfoList = TextView(this).apply {
            textSize = 11f
            setTextColor(SUB)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setTextIsSelectable(true)
            background = roundedBg(INFO_LIST_BG, 10)
        }
        speechInfoScroll = ScrollView(this).apply {
            visibility = View.GONE
            addView(speechInfoList, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        val infoScrollWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(0), dp(10), dp(6))
            visibility = if (showSpeechInfo) View.VISIBLE else View.GONE
            addView(speechInfoScroll, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(140)
            ))
        }
        root.addView(infoScrollWrap)
        speechInfoRow.setOnClickListener {
            speechLogExpanded = !speechLogExpanded
            speechInfoScroll.visibility = if (speechLogExpanded) View.VISIBLE else View.GONE
            updateSpeechInfoRow()
        }

        // Measure both cards during the first layout, before a time-sensitive submission.
        bigOverlay = FrameLayout(this).apply {
            visibility = View.INVISIBLE
            isClickable = true
            setBackgroundColor(0x73000000)
        }
        bigCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundedBg(CARD, 30)
            setPadding(dp(24), dp(28), dp(24), dp(26))
        }
        bigCodeText = TextView(this).apply {
            text = "0000"
            textSize = 68f
            setAutoSizeTextTypeUniformWithConfiguration(26, 68, 2, TypedValue.COMPLEX_UNIT_SP)
            maxLines = 1
            setTextColor(ACCENT)
            gravity = Gravity.CENTER
            letterSpacing = .09f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }
        bigCard.addView(bigCodeText, LinearLayout.LayoutParams(-1, dp(92)))
        val submitPulse = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        bigCard.addView(submitPulse, LinearLayout.LayoutParams(dp(24), dp(24)))
        submitHint = TextView(this).apply {
            text = "正在填写签到码"
            textSize = 16f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(12), 0, 0)
        }
        bigCard.addView(submitHint, LinearLayout.LayoutParams(-1, -2))
        bigOverlay.addView(bigCard, FrameLayout.LayoutParams(
            minOf(resources.displayMetrics.widthPixels - dp(48), dp(348)), -2, Gravity.CENTER))
        // 浮层加入最外层 FrameLayout（在主内容之上，全屏覆盖）
        rootFrame.addView(root, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        rootFrame.addView(bigOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // 签到完成覆盖页：输码后 URL 跳 #/sign/in/detail（签到成功）自动弹出，
        // 全屏展示考勤统计（数据从网页正文解析），用户点"返回签到"关闭后回签到页继续签下一门
        resultOverlay = FrameLayout(this).apply {
            visibility = View.INVISIBLE
            isClickable = true
            setBackgroundColor(0x88000000.toInt())   // 半透明遮罩
        }
        val resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundedBg(CARD, 30)
            setPadding(dp(30), dp(30), dp(30), dp(26))
        }
        // 成功徽章：反色印章——外层 SUCCESS 大圆环 + 内圈白圆 + SUCCESS 对勾（真正的印章质感）
        val badgeWrap = FrameLayout(this).apply {
            background = roundedBg(SUCCESS, 100)
        }
        val badge = TextView(this).apply {
            text = "✓"
            textSize = 42f
            gravity = Gravity.CENTER
            setTextColor(SUCCESS)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            background = roundedBg(0xFFFFFFFF.toInt(), 100)
        }
        successCard = resultCard
        successBadge = badgeWrap
        badgeWrap.addView(badge, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        resultCard.addView(badgeWrap, LinearLayout.LayoutParams(dp(86), dp(86)))
        val resultTitle = TextView(this).apply {
            text = "签到成功"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(dp(0), dp(12), dp(0), dp(0))
        }
        successTitle = resultTitle
        resultCard.addView(resultTitle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        resultCourseText = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(SUB)
            setPadding(dp(0), dp(8), dp(0), dp(0))
        }
        resultCard.addView(resultCourseText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        // 考勤统计卡片（回执式明细：标题用强调色，数值区层次分明）
        val statsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(LIGHT, 20)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        // 考勤数据加载指示：签到成功瞬间先弹「正在加载考勤数据…」+ 转圈，数据就绪后收起并平滑过渡
        resultLoadingBar = ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            visibility = View.GONE
        }
        statsCard.addView(resultLoadingBar, LinearLayout.LayoutParams(dp(28), dp(28)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(4)
        })
        statsCard.addView(TextView(this).apply {
            text = "学勤预警"
            textSize = 12f
            setTextColor(ACCENT)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        resultHoursText = TextView(this).apply {
            textSize = 15f
            setTextColor(TEXT)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(dp(0), dp(6), dp(0), dp(2))
        }
        statsCard.addView(resultHoursText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        resultRatioText = TextView(this).apply {
            textSize = 24f
            setTextColor(ACCENT)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }
        statsCard.addView(resultRatioText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        resultStatsText = TextView(this).apply {
            textSize = 14f
            setTextColor(TEXT)
            setPadding(dp(0), dp(10), dp(0), dp(0))
        }
        statsCard.addView(resultStatsText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        resultCard.addView(statsCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(18) })
        // 提醒小字（网页真实文案）
        resultCard.addView(TextView(this).apply {
            text = "考勤统计以学校最新记录为准。"
            textSize = 11f
            setTextColor(SUB)
            setPadding(dp(0), dp(12), dp(0), dp(0))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        // 返回签到按钮：关闭覆盖页 → 回签到页继续
        val backBtn = button("返回签到", ACCENT, 0xFFFFFFFF.toInt(), big = true, radius = 18)
        backBtn.setOnClickListener { dismissSignResultOverlay() }
        resultCard.addView(backBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) })
        // 覆盖页卡片：固定宽度（屏宽减边距）避免 WRAP_CONTENT + MATCH_PARENT 组合下长文案
        // （课程名/提醒/考勤统计）换行异常显示不全；高度随内容自适应
        resultOverlay?.addView(ScrollView(this).apply { addView(resultCard) }, FrameLayout.LayoutParams(
            minOf(resources.displayMetrics.widthPixels - dp(40), dp(440)), -2, Gravity.CENTER
        ).apply { setMargins(0, dp(40), 0, dp(40)) })
        rootFrame.addView(resultOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // 彩带层最后 addView：盖在所有浮层（大数字/覆盖页/无效弹窗）之上，纯装饰不拦截点击
        celebration = SignCelebration(this, ACCENT, SUCCESS)
        rootFrame.addView(celebration, FrameLayout.LayoutParams(-1, -1))

        // 启动层最后 addView：rootFrame 是 FrameLayout，后加的在最上层——
        // 主界面先铺好，splash 盖在最上面才可见（首帧品牌色由 windowBackground 兜底）
        if (::splashLayer.isInitialized) {
            rootFrame.addView(splashLayer, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }

        setContentView(rootFrame)
        val clockFormat = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA)
        handler.post(object : Runnable {
            override fun run() {
                if (::clockText.isInitialized) {
                    clockText.text = clockFormat.format(java.util.Date())
                }
                handler.postDelayed(this, 1000)
            }
        })
    }

    // ------------------------------------------------------------------ 首次启动引导（免责声明 + 权限 + 进设置）

    /** 当前 App 版本名（免责声明与同意记录用） */
    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    /** 震动反馈（紧实短促：系统预定义点击效果，走系统触觉引擎，LRA 马达上干脆利落；
     *  旧版用 createOneShot + DEFAULT_AMPLITUDE 振幅偏弱、发"松"）
     *  仅用于：输入数字、设置项反馈 */
    private fun vibrate() {
        try {
            val v = getSystemService(android.os.Vibrator::class.java) ?: return
            if (v.hasVibrator()) {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    v.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_CLICK))
                } else if (android.os.Build.VERSION.SDK_INT >= 26) {
                    // 低版本无预定义效果：满振幅 + 极短时长模拟干脆点击
                    v.vibrate(android.os.VibrationEffect.createOneShot(25, 255))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(20)
                }
            }
        } catch (e: Exception) {}
    }

    /** 签到成功震动反馈（稍重一档的系统预定义效果，依旧干脆，不拖沓） */
    private fun vibrateHeavy() {
        try {
            val v = getSystemService(android.os.Vibrator::class.java) ?: return
            if (v.hasVibrator()) {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    v.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_HEAVY_CLICK))
                } else if (android.os.Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(android.os.VibrationEffect.createOneShot(35, 255))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(30)
                }
            }
        } catch (e: Exception) {}
    }

    /** 快速震动两下（提示错误：签到码无效）——节奏收紧，双段短促 */
    private fun vibrateDouble() {
        try {
            val v = getSystemService(android.os.Vibrator::class.java) ?: return
            if (v.hasVibrator()) {
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    v.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 30, 25, 30), -1))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(longArrayOf(0, 30, 25, 30), -1)
                }
            }
        } catch (e: Exception) {}
    }

    /** 同意条款后进入分步引导，支持恢复上次未完成的步骤。 */
    private fun showGuideOverlay() {
        guideOverlay = rootFrame
        if (credStore.disclaimerAccepted()) {
            showGuideSteps()
            return
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(BG)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(column)
        }
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setLineSpacing(dp(3).toFloat(), 1.06f)
        }
        column.addView(label("上课啦    ·    v" + appVersion(), 13f, ACCENT, true))
        column.addView(label("免责声明", 29f, TEXT, true).apply { setPadding(0, dp(6), 0, dp(6)) })
        column.addView(label(Disclaimer.intro, 15f, SUB).apply { setPadding(0, 0, 0, dp(8)) })
        Disclaimer.sections.forEachIndexed { i, (title, body) ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(CARD, 20)
                setPadding(dp(17), dp(14), dp(17), dp(15))
            }
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(label("0${i+1}", 12f, palette.onAccent, true).apply {
                gravity = Gravity.CENTER
                background = roundedBg(ACCENT, 10)
            }, LinearLayout.LayoutParams(dp(34),dp(28)))
            row.addView(label(title, 17f, TEXT, true).apply { setPadding(dp(10),0,0,0) })
            card.addView(row)
            card.addView(label(body, 15f, TEXT).apply { setPadding(0,dp(8),0,0) })
            column.addView(card, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(10) })
        }
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), dp(10), dp(20), dp(14))
        }
        val exit = button("不同意", LIGHT, TEXT, big = true, radius = 18)
        exit.setOnClickListener { finish() }
        val next = button("继续阅读", ACCENT, palette.onAccent, big = true, radius = 18)
        footer.addView(exit, LinearLayout.LayoutParams(0,-2,1f))
        footer.addView(next, LinearLayout.LayoutParams(0,-2,1.6f).apply { marginStart = dp(12) })
        page.addView(footer, LinearLayout.LayoutParams(-1,-2))
        var atEnd = false
        fun updateAction() {
            val reached = !scroll.canScrollVertically(1)
            if (reached != atEnd) {
                atEnd = reached
                next.text = if (reached) "同意并继续" else "继续阅读"
            }
        }
        scroll.doOnPreDraw { updateAction() }
        scroll.setOnScrollChangeListener { _,_,_,_,_ -> updateAction() }
        scroll.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> updateAction() }
        next.setOnClickListener {
            if (scroll.canScrollVertically(1) || !atEnd) {
                scroll.smoothScrollBy(0, (scroll.height * .84f).toInt())
                updateAction()
                return@setOnClickListener
            }
            next.isEnabled = false
            credStore.setDisclaimerAccepted("同意时间 " + java.time.Instant.now() + " | 版本 " + appVersion())
            showGuideSteps()
            rootFrame.removeView(page)
        }
        rootFrame.addView(page, FrameLayout.LayoutParams(-1,-1))
        // Prepare the local welcome page only after the consent screen has drawn.
        page.doOnPreDraw {
            page.post {
                android.os.Looper.myQueue().addIdleHandler {
                    if (page.isAttachedToWindow && !isFinishing && !isDestroyed &&
                        !isPaused && scroll.scrollY == 0 && !credStore.disclaimerAccepted()) {
                        showGuideSteps(preload = true)
                    }
                    false
                }
            }
        }
    }

    private var preparedGuide: androidx.compose.ui.platform.ComposeView? = null

    private fun showGuideSteps(preload: Boolean = false) {
        val overlay = guideOverlay ?: return
        updateGuidePermState()
        val view = preparedGuide ?: androidx.compose.ui.platform.ComposeView(this).apply {
            visibility = View.INVISIBLE
            setContent {
                QuickSignTheme {
                    Guide(
                        initial = credStore.pendingGuide() ?: GuideStep.START,
                        location = guideLocation.value, microphone = guideMic.value,
                        requestLocation = {
                            requestedLocation = true
                            permissionsLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION))
                        },
                        requestMic = { permissionsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) },
                        onStep = credStore::setGuide,
                        setup = { user, password ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    credStore.save(user, password)
                                    credStore.setAutoLogin(true)
                                }.isSuccess
                            }
                        },
                        saveMiMo = { key, listen ->
                            withContext(Dispatchers.IO) {
                                runCatching { credStore.configureMiMo(key, listen) }.isSuccess
                            }
                        },
                        done = {
                            if (credStore.pendingGuide() != null) {
                                credStore.setGuide(null)
                                recreate()
                            }
                        }
                    )
                }
            }
        }.also {
            preparedGuide = it
            overlay.addView(it, 0, FrameLayout.LayoutParams(-1, -1))
        }
        if (!preload) {
            view.visibility = View.VISIBLE
            view.requestApplyInsets()
            view.arrive()
        }
    }

    private fun updateGuidePermState() {
        guideLocation.value = hasLocationPermission()
        guideMic.value = hasRecordPermission()
    }

    // ------------------------------------------------------------------ 内嵌启动层（开屏）

    /** 花哨开屏动画的元素引用（buildSplashLayer 里创建，playSplashAnimation 里驱动） */
    private lateinit var splashIcon: ImageView
    private lateinit var splashSlotRow: LinearLayout
    private lateinit var splashSlots: List<View>
    private lateinit var splashTitle: TextView
    private var splashAnimSet: ValueAnimator? = null

    /** 开屏动效从首帧布局完成后开始。 */
    private fun buildSplashLayer() {
        val palette = ThemePalette.palette(themeStyle(), isNight)
        splashLayer = FrameLayout(this)
        // 背景：主题强调色 → 近黑对角渐变（无论浅色/深色主题，开屏都是深色系，白色元素始终清晰）
        val bg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(palette.accent, 0xFF101419.toInt())
        )
        splashLayer.background = bg
        // 两处柔和光斑（左上 / 右下），增加画面层次
        fun glowSpot(size: Int, color: Int, x: Int, y: Int) {
            val spot = View(this)
            spot.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(color, color)).apply {
                shape = GradientDrawable.OVAL
                setSize(size, size)
            }
            splashLayer.addView(spot, FrameLayout.LayoutParams(size, size).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = x
                topMargin = y
            })
        }
        glowSpot(dp(180), Color.argb(28, 255, 255, 255), -dp(60), -dp(50))
        glowSpot(dp(160), Color.argb(20, 255, 255, 255), dp(240), dp(560))

        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        // 图标（单独弹入）
        val iconWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(112), dp(112))
        }
        splashIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher)
            alpha = 0f
            scaleX = 0.25f
            scaleY = 0.25f
        }
        iconWrap.addView(splashIcon, FrameLayout.LayoutParams(dp(88), dp(88), Gravity.CENTER))
        center.addView(iconWrap, LinearLayout.LayoutParams(dp(112), dp(112)))

        // 四位码槽（4 条横线，逐个点亮 = 输入签到码的仪式感；点亮后整体平移到主页四位横线完成衔接）
        splashSlotRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val slotColors = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFFFE082.toInt(), 0xFFB3E5FC.toInt(), 0xFFC5E1A5.toInt()
        )
        splashSlots = (0 until 4).map { i ->
            View(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    intArrayOf(slotColors[i], slotColors[i])).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(3).toFloat()
                }
                alpha = 0f
                scaleX = 0f
            }
        }
        splashSlots.forEach { s ->
            splashSlotRow.addView(s, LinearLayout.LayoutParams(dp(26), dp(6)).apply {
                marginStart = dp(7)
                marginEnd = dp(7)
                topMargin = dp(24)
            })
        }
        center.addView(splashSlotRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        splashTitle = TextView(this).apply {
            text = "上课啦"
            textSize = 30f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            alpha = 0f
            translationY = dp(10).toFloat()
        }
        center.addView(splashTitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(26) })

        splashLayer.addView(center, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))

        splashLayer.doOnPreDraw {
            if (guideOverlay != null || !ValueAnimator.areAnimatorsEnabled()) {
                dismissSplash()
            } else if (!splashDismissed) {
                splashLayer.postOnAnimation { if (!isDestroyed && !splashDismissed) playSplashAnimation() }
            }
        }
    }

    private fun playSplashAnimation() {
        val distance = dp(12)
        fun phase(t: Float, start: Float, span: Float) =
            easeOut.getInterpolation(((t - start) / span).coerceIn(0f, 1f))
        splashAnimSet = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 740
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                val icon = phase(t, 0f, .56f)
                splashIcon.alpha = icon
                splashIcon.scaleX = .72f + .28f * icon
                splashIcon.scaleY = splashIcon.scaleX
                for (i in splashSlots.indices) {
                    val f = phase(t, .14f + i * .085f, .36f)
                    splashSlots[i].alpha = f
                    splashSlots[i].scaleX = f
                }
                val title = phase(t, .22f, .52f)
                splashTitle.alpha = title
                splashTitle.translationY = (1 - title) * distance
                if (t >= 1f) splashLayer.post { if (!isDestroyed) dismissSplash() }
            }
            start()
        }
    }

    private fun dismissSplash() {
        if (splashDismissed || !::splashLayer.isInitialized) return
        splashDismissed = true
        splashAnimSet?.cancel()
        splashLayer.animate().alpha(0f).setDuration(195).setInterpolator(easeOut)
            .withEndAction { splashLayer.visibility = View.GONE }.start()
    }

    // ------------------------------------------------------------------ 原生签到面板

    /** 显示原生签到面板（网页隐藏，后台继续加载/提交）；
     * 注意：启动时 WebView 尚未加载页面，绝不能在这里执行 JS（部分系统 WebView 会 native 崩溃），
     * 网页残留清除移到进入签到页时（signReady 首次 true）执行 */
    private fun showSignPanel() {
        if (signPanelShown) return
        signPanelShown = true
        webView.visibility = View.GONE
        signPanelWrap?.reveal(true)
        signPanel.visibility = View.VISIBLE
        backPanelBtn.visibility = View.GONE
        toggleWebBtn.text = "查看网页"
        manualCode = ""
        updatePanelDisplay()
        opLog("界面", "显示签到键盘")
        // 回到键盘面板时，后台网页自动跳回签到页（否则停留在课表/考勤等页面，面板一直显示加载中）。
        // 若正在 SSO 登录页则打断登录流程，不动
        val cur = webView.url ?: ""
        if (webViewStarted && LoginSession.isSite(cur) && !signResultShown && submission == null && Uri.parse(cur).fragment?.substringBefore('?') != "/sign/in") {
            webView.loadUrl(SignInjector.HOME_URL)
        }
    }

    /** 「查看网页」与「返回签到页」切换 */
    private fun toggleWebView() {
        if (codeSubmitting) return
        if (signPanelShown) showWebOnly() else showSignPanel()
    }

    private fun beginCodeFeedback(code: String) {
        bigOverlay.animate().cancel()
        bigCard.animate().cancel()
        codeSubmitting = true
        slowNotice = false
        manualCode = code
        updatePanelDisplay()
        setKeysEnabled(false)
        bigCodeText.text = code
        submitHint.animate().cancel()
        submitHint.alpha = 1f
        submitHint.translationY = 0f
        submitHint.text = if (previewActive) "演示 · 正在填写签到码" else "正在填写签到码"
        bigOverlay.alpha = 0f
        bigOverlay.visibility = View.VISIBLE
        bigCard.scaleX = .86f
        bigCard.scaleY = .86f
        val offset = if (panelCodeDisplay.isShown && panelCodeDisplay.height > 0) {
            val pos = IntArray(2)
            panelCodeDisplay.getLocationInWindow(pos)
            val center = pos[1] + panelCodeDisplay.height / 2
            rootFrame.getLocationInWindow(pos)
            (center - pos[1] - rootFrame.height / 2).coerceIn(-dp(96), dp(96))
        } else dp(28)
        bigCard.translationY = offset.toFloat()
        bigOverlay.animate().alpha(1f).setDuration(190).setInterpolator(easeOut).start()
        bigCard.animate().translationY(0f).scaleX(1f).scaleY(1f)
            .setInterpolator(easeOut).setDuration(310).start()
    }

    private fun submissionMessage(message: String) {
        val label = if (previewActive) "演示 · $message" else message
        if (!codeSubmitting || submitHint.text == label) return
        submitHint.text = label
        submitHint.arrive()
    }

    private fun endCodeFeedback() {
        if (!codeSubmitting) return
        codeSubmitting = false
        setKeysEnabled(true)
        manualCode = ""
        updatePanelDisplay()
        bigCard.animate().cancel()
        bigCard.animate().scaleX(.94f).scaleY(.94f).translationY(-dp(10).toFloat()).setDuration(165).start()
        bigOverlay.animate().alpha(0f).setDuration(180).withEndAction {
            if (!codeSubmitting) bigOverlay.visibility = View.INVISIBLE
        }.start()
    }

    private fun setKeysEnabled(enabled: Boolean) {
        panelKeyGrid?.let { grid ->
            for (i in 0 until grid.childCount) grid.getChildAt(i).isEnabled = enabled
        }
    }

    /** 切到网页（面板整体隐藏，网页全屏）；顶部显示「返回签到」按钮 */
    private fun showWebOnly() {
        signPanelShown = false
        runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(locationListener) }
        lastLocReqAt = 0
        // 切到网页视图 = 签到码已提交/用户在看网页 → 后台不再需要监听，立即停止全部监听（省电、防误报）
        stopListeningQuiet()
        webView.reveal(true)
        signPanelWrap?.visibility = View.GONE   // 必须隐藏外层容器，否则空容器仍占一半屏
        signPanel.visibility = View.GONE
        backPanelBtn.visibility = View.VISIBLE
        toggleWebBtn.text = "返回签到页"
    }

    /** Empty slots retain their rounded background. */
    private fun updatePanelDisplay() {
        for (i in 0 until 4) {
            val ch = if (i < manualCode.length) manualCode[i].toString() else ""
            val d = codeDigitViews[i]
            if (ch.isEmpty()) {
                if (d.visibility != View.VISIBLE || d.tag == "leaving") continue
                d.tag = "leaving"
                d.animate().cancel()
                d.animate().alpha(0f).translationY(-dp(6).toFloat()).scaleX(.84f).scaleY(.84f)
                    .setDuration(110).withEndAction {
                        if (d.tag == "leaving") {
                            d.visibility = View.INVISIBLE
                            d.tag = null
                        }
                    }.start()
            } else if (d.tag == "leaving" || d.visibility != View.VISIBLE || d.text.toString() != ch) {
                d.tag = null
                d.animate().cancel()
                d.text = ch
                d.visibility = View.VISIBLE
                d.alpha = 0f
                d.translationY = dp(9).toFloat()
                d.scaleX = .78f
                d.scaleY = .78f
                d.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(155).setInterpolator(easeOut).start()
            }
        }
    }

    /**
     * 面板键盘输入：攒满 4 位后再注入（避免逐位注入被轮询误重置）。
     * 网页未就绪时先缓存，就绪后自动补输；del/clear 就地编辑。
     */
    private fun onPanelKey(d: String) {
        if (previewActive || submission != null || codeSubmitting || invalidShown || signResultShown) return
        when (d) {
            "del" -> {
                pendingPanelCode = ""
                if (manualCode.isNotEmpty()) manualCode = manualCode.dropLast(1)
                updatePanelDisplay()
                return
            }
            "clear" -> {
                manualCode = ""
                pendingPanelCode = ""
                updatePanelDisplay()
                return
            }
        }
        if (manualCode.length >= 4) return
        manualCode += d
        updatePanelDisplay()
        if (manualCode.length == 4) {
            val code = manualCode
            addSpeechInfo("输入", "输满 $code，准备提交")
            if (signReady) {
                // 网页就绪：整体注入（jsFillCode 盲输，可靠），成功后自动切网页显示结果
                submitCode(code)
            } else {
                // 网页未就绪：缓存，就绪后自动补输
                pendingPanelCode = code
                addSpeechInfo("提示", "网页未就绪，就绪后自动补输 $code")
                toast("网页未就绪，将自动补输 $code")
            }
        }
    }

    /** 网页就绪后，把面板上提前输满的码补注入（网页加载慢的容错） */
    private fun flushPendingPanelInput() {
        if (previewActive || !signPanelShown || !signReady || submission != null || invalidShown || signResultShown) return
        if (pendingPanelCode.isEmpty()) return
        val code = pendingPanelCode
        pendingPanelCode = ""
        addSpeechInfo("输入", "网页就绪，补输 $code")
        submitCode(code)
    }

    // ------------------------------------------------------------------ WebView

    private var resettingSession = false

    private fun openAccount() {
        if (resettingSession) return
        login.reset()
        pollEpoch++
        pollRunning = false
        documentReady = false
        loginFlowPending = true
        pageGeneration++
        if (!credStore.needsSessionReset()) {
            webView.loadUrl(SignInjector.HOME_URL)
            return
        }
        finishSubmission(SignRecord.STATUS_INVALID)
        endCodeFeedback()
        hideResultWaiting()
        resettingSession = true
        stopListeningQuiet()
        signReady = false
        prevSigned = false
        requestedLocation = false
        pendingPanelCode = ""
        manualCode = ""
        updatePanelDisplay()
        retryLogin.visibility = View.GONE
        statusText.text = "正在清除网页数据…"
        // Detach the old document before clearing storage. A new WebView also resets
        // sessionStorage, form flags, back history and pending requests from the previous login.
        val old = webView
        val parent = old.parent as ViewGroup
        val index = parent.indexOfChild(old)
        val params = old.layoutParams
        val visible = old.visibility
        old.stopLoading()
        old.webChromeClient = null
        old.webViewClient = WebViewClient()
        old.clearCache(true)
        old.clearFormData()
        parent.removeView(old)
        old.destroy()
        webView = WebView(this).apply { visibility = visible }
        parent.addView(webView, index, params)
        setupWebView()
        android.webkit.WebStorage.getInstance().deleteAllData()
        android.webkit.CookieManager.getInstance().removeAllCookies {
            if (isDestroyed || isFinishing) return@removeAllCookies
            resettingSession = false
            credStore.setSessionReset(false)
            LoginSession.flush()
            if (!isPaused) login.resume()
            statusText.text = "正在重新登录数字杭电…"
            webView.loadUrl(SignInjector.HOME_URL)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val s = webView.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        android.webkit.CookieManager.getInstance().setAcceptCookie(true)
        login = LoginSession(webView, credStore,
            message = { notice ->
                loginNotice = notice
                statusText.text = notice
                if (!signReady) statusWrap?.visibility = View.VISIBLE
            },
            manual = {
                dismissSplash()
                statusWrap?.visibility = View.VISIBLE
                showWebOnly()
            },
            retry = { notice ->
                loginNotice = notice
                statusText.text = notice
                statusWrap?.visibility = View.VISIBLE
                retryLogin.visibility = View.VISIBLE
                if (!signReady) {
                    panelTitleText.text = "连接未完成"
                    loadingBar?.reveal(false)
                }
                dismissSplash()
            },
            authenticated = {
                loginNotice = null
                retryLogin.visibility = View.GONE
                statusWrap?.visibility = if (credStore.hideStatusBar()) View.GONE else View.VISIBLE
                statusText.text = "已登录，正在打开签到页…"
                dismissSplash()
                if (loginFlowPending && !prevSigned && !signResultShown) {
                    loginFlowPending = false
                    if (!signPanelShown) showSignPanel() else gotoSignPageIfNeeded()
                } else if (signPanelShown) gotoSignPageIfNeeded()
            }
        )
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setGeolocationEnabled(true)
        s.javaScriptCanOpenWindowsAutomatically = true
        s.cacheMode = WebSettings.LOAD_DEFAULT

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (!webViewStarted || isDestroyed) return
                pageProgress.apply {
                    animate().cancel()
                    if (newProgress < progress) progress = 0
                    setProgress(newProgress, true)
                    if (newProgress >= 100) {
                        animate().alpha(0f).setStartDelay(130).setDuration(160).start()
                    } else if (alpha < 1f) {
                        animate().alpha(1f).setStartDelay(0).setDuration(100).start()
                    }
                }
            }

            override fun onGeolocationPermissionsHidePrompt() {
                pendingGeoCallback = null
                pendingGeoOrigin = null
            }


            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                if (!LoginSession.isSite(origin) || !LoginSession.isSite(webView.url) || isPaused) {
                    callback.invoke(origin, false, false)
                } else if (hasLocationPermission()) {
                    callback.invoke(origin, true, false)
                } else {
                    if (requestedLocation) {
                        callback.invoke(origin, false, false)
                        return
                    }
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    requestNeededPermissions()
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return handleUrl(url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (view !== webView || resettingSession) return
                pageGeneration++
                documentReady = false
                signReady = false
                if (url == "about:blank") return
                retryLogin.visibility = View.GONE
                loginNotice = null
                val auth = LoginSession.isAuth(url)
                stopListeningQuiet()
                if (auth) {
                    loginFlowPending = true
                    if (submission != null) {
                        finishSubmission(SignRecord.STATUS_INVALID)
                        invalidShown = false
                        invalidOverlay?.dismiss()
                        endCodeFeedback()
                        hideResultWaiting()
                        DebugLog.warn("登录", "签到期间需要重新认证，请在登录后核对结果")
                    }
                }
                statusText.text = if (auth) "正在连接数字杭电…" else "正在检查登录状态…"
                if (!codeSubmitting) {
                    // 新页面加载：标题回"加载中…"，四位横线与键盘未就绪，恢复加载动画
                    panelTitleText.text = if (auth) "正在登录" else "正在连接"
                    panelTitleText.setTextColor(SUB)
                    panelKeyGrid?.visibility = View.GONE
                    panelCodeDisplay.visibility = View.GONE
                    loadingBar?.reveal(true)
                    locLoadingBar?.visibility = View.GONE
                }
                filling = false
                signPageFirstSeenAt = 0L
                login.navigating(url)
                val page = pageGeneration
                handler.postDelayed({
                    if (page == pageGeneration && !resettingSession && !isDestroyed && !isPaused) {
                        if (!documentReady) login.failed("网页加载时间过长。请检查网络，或点「重试」。")
                        else if (login.verified && signPanelShown && !signReady && !prevSigned && !signResultShown) {
                            login.failed("已登录，但签到页未加载完成。请重试或查看网页。")
                        }
                    }
                }, 12000)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (!request.isForMainFrame || resettingSession || request.url.toString() != view.url) return
                login.failed("无法打开学校网页，请检查网络连接后重试。")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: android.webkit.WebResourceResponse) {
                if (request.isForMainFrame && request.url.toString() == view.url && response.statusCode >= 500) {
                    login.failed("学校服务暂时不可用（${response.statusCode}），请稍后重试。")
                }
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (resettingSession || view !== webView || url == "about:blank" ||
                    url.substringBefore('#') != view.url?.substringBefore('#')) return
                documentReady = true
                if (pollRunning) login.check() else startPolling()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (resettingSession || view !== webView || url == "about:blank" ||
                    url.substringBefore('#') != view.url?.substringBefore('#')) return
                if (!documentReady) onPageCommitVisible(view, url)
                if (LoginSession.isSite(url)) DebugLog.info("登录", "签到网站加载完成")
            }
        }
    }

    private fun handleUrl(url: String): Boolean {
        val host = Uri.parse(url).host ?: return false
        val allowed = listOf("hdu.edu.cn", "alicdn.com", "aliyuncs.com").any {
            host == it || host.endsWith(".$it")
        }
        if (allowed) return false
        if (url.startsWith("http")) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                // 无浏览器可打开时忽略
            }
            return true
        }
        return false
    }

    // ------------------------------------------------------------------ JS 通信

    private fun evalJs(js: String, onResult: (String?) -> Unit) {
        webView.evaluateJavascript(js) { raw ->
            var v: String? = raw
            if (raw != null && raw.isNotEmpty()) {
                v = try {
                    (JSONTokener(raw).nextValue() as? String) ?: raw
                } catch (e: Exception) {
                    raw
                }
            }
            onResult(v)
        }
    }

    // ------------------------------------------------------------------ 轮询状态机

    // ------------------------------------------------------------------ 课表：面板动态显示当前课程

    /** 课表：优先用本地已下载的课表；没有才拉取一次并固定保存（之后离线使用，不再刷新） */
    /** 当前课程匹配：正在上课，或下课后 5 分钟内仍显示（老师下课点名场景，宽限 5 分钟）；
     *  无课时若今天接下来还有课，显示下一节课提醒 */
    private fun updateCourseDisplay() {
        val now = System.currentTimeMillis()
        val cur = ScheduleParser.current(scheduleCourses, now)
        if (cur != null) {
            val time = ScheduleParser.timeRange(cur.start, cur.end)
            courseText.text = cur.name
            courseDetailText.text = listOfNotNull(
                time,
                cur.location.ifBlank { null },
                cur.teacher.ifBlank { null }
            ).joinToString(" · ")
        } else {
            if (scheduleCourses.isEmpty()) {
                val hasIcs = !credStore.scheduleCacheIcs().isNullOrBlank()
                courseText.text = if (hasIcs) "当前无课" else "当前无课（课表未导入）"
                courseDetailText.text = if (hasIcs) "" else "右上角设置 → 导入课表（ICS 文件）"
            } else {
                // 无当前课：若接下来还有课，做下一节课提醒（当天只显示时间，跨天补日期）
                val next = scheduleCourses.firstOrNull { it.start > now }
                if (next != null) {
                    val time = ScheduleParser.nextTime(next.start, now)
                    courseText.text = "当前无课"
                    courseDetailText.text = "${next.name} · $time 开始"   // 前缀"下一节课："已按用户要求删除
                } else {
                    courseText.text = "当前无课"
                    courseDetailText.text = "课表中没有后续课程"
                }
            }
        }
    }

    private fun startPolling() {
        if (pollRunning) return
        pollRunning = true
        pollTick(pollEpoch)
    }

    private fun pollTick(epoch: Int) {
        if (!pollRunning || epoch != pollEpoch) return
        if (resettingSession || !documentReady || isPaused) {
            handler.postDelayed({ pollTick(epoch) }, POLL_INTERVAL)
            return
        }
        val curUrl = webView.url ?: ""
        login.check()
        if (!LoginSession.isSite(curUrl)) {
            handler.postDelayed({ pollTick(epoch) }, POLL_INTERVAL)
            return
        }
        // 签到面板显示时，非签到路由整页导航回签到页（SPA 从 #/sign/in 初始化，登录态在 cookie，稳定停留；
        // 节流 2 秒 + 10 秒内最多 3 次，防站点路由再次拉回造成无限重载；
        // 已签到成功(prevSigned)时不触发，避免冲掉签到完成状态）
        if (login.verified && signPanelShown && !prevSigned && submission == null) {
            val u = curUrl
            val onWrongRoute = u.contains("hdu.edu.cn") && u.contains("#/") && !u.contains("#/sign/")
            if (onWrongRoute) {
                if (System.currentTimeMillis() - lastSignNavResetAt > 10000) {
                    signNavCount = 0
                    lastSignNavResetAt = System.currentTimeMillis()
                }
                if (signNavCount < 3 && System.currentTimeMillis() - lastSignNavAt > 2000) {
                    lastSignNavAt = System.currentTimeMillis()
                    signNavCount++
                    webView.loadUrl(SignInjector.HOME_URL)
                } else if (signNavCount >= 3) {
                    statusText.text = "签到页恢复失败，请点「查看网页」"
                }
            }
        }
        val page = pageGeneration
        val pending = submission
        evalJs(SignInjector.JS_DETECT_STATE) { raw ->
            if (page != pageGeneration || pending !== submission || isPaused || !LoginSession.isSite(webView.url)) {
                handler.postDelayed({ pollTick(epoch) }, POLL_INTERVAL)
                return@evalJs
            }
            handleState(raw)
            if (retryLogin.visibility == View.VISIBLE) loginNotice?.let { statusText.text = it }
            flushPendingPanelInput()
            // 课表：每 60 秒匹配一次当前课程（本地数据，不重新拉取；无本地课表时首次会自动下载一次）
            if (System.currentTimeMillis() - lastScheduleTickAt >= 60000L) {
                lastScheduleTickAt = System.currentTimeMillis()
                updateCourseDisplay()
            }
            handler.postDelayed({ pollTick(epoch) }, POLL_INTERVAL)
        }
    }

    private fun handleState(raw: String?) {
        val st = try { JSONObject(raw ?: "") } catch (e: Exception) { null } ?: return
        val sign = st.optBoolean("sign")
        val sign2 = st.optBoolean("sign2")
        val loc = st.optBoolean("loc")
        val waitingForLocation = sign && !loc && login.verified
        if (!waitingForLocation || resultWaiting || filling) locLoadingBar?.reveal(false)
        val signed = st.optBoolean("signed")
        submission?.let { current ->
            val now = android.os.SystemClock.elapsedRealtime()
            when (current.step(now, signed, slowNotice)) {
                SignAttempt.Step.CHECK_DETAIL -> {
                    val detail = st.optString("detail")
                    val data = Attendance.confirmed(detail)
                    when {
                        Attendance.rejected(detail) -> {
                            finishSubmission(SignRecord.STATUS_REJECTED)
                            showInvalidOverlay("签到未成功", "学校页面提示签到失败，请核对签到码和签到时间。")
                        }
                        data != null -> confirmSign(data)
                        now - current.elapsedStart >= 12000 -> timeoutSign()
                        else -> {
                            filling = false
                            showResultWaiting("正在核对签到结果")
                            statusText.text = "正在核对学校返回的签到结果…"
                        }
                    }
                }
                SignAttempt.Step.WARN -> {
                    slowNotice = true
                    submissionMessage("学校响应较慢，仍在等待")
                }
                SignAttempt.Step.TIMEOUT -> timeoutSign()
                SignAttempt.Step.WAIT -> Unit
            }
        }

        when {
            signed -> {
                signReady = false
                signPageFirstSeenAt = 0L
                prevSigned = true
            }
            sign || sign2 -> {
                if (!signReady && retryLogin.visibility != View.VISIBLE) {
                    DebugLog.info("登录", "签到表单已就绪")
                    statusWrap?.visibility = if (credStore.hideStatusBar()) View.GONE else View.VISIBLE
                }
                signReady = true
                // 登录流程刚完成（页面从登录页回跳到签到页）：立即切回键盘面板，不等 probe（更快）
                if (loginFlowPending && !prevSigned && !signResultShown) {
                    loginFlowPending = false
                    showSignPanel()
                }
                dismissSplash() // 页面就绪：启动层提前淡出（无需等满 1.6 秒）
                if (codeSubmitting || filling || invalidShown || signResultShown) return
                if (!resultWaiting) {
                // Resolve the state once per poll so an unchanged screen never restarts its entrance.
                loadingBar?.reveal(false)
                prevSigned = false
                if (signPageFirstSeenAt == 0L) signPageFirstSeenAt = System.currentTimeMillis()
                if (waitingForLocation) {
                    // 已登录但定位未拿到：等定位，必要时刷新（未登录时不刷新，避免反复加载）
                    val elapsed = System.currentTimeMillis() - signPageFirstSeenAt
                    // 定位中转圈显示在键盘位置（与加载动画同款大转圈），键盘与四位横线暂隐
                    panelTitleText.text = "定位中"
                    panelTitleText.setTextColor(SUB)
                    panelKeyGrid?.visibility = View.GONE
                    panelCodeDisplay.visibility = View.GONE
                    loadingBar?.reveal(false)
                    locLoadingBar?.reveal(true)
                    statusText.text = "签到就绪：等待定位…"
                    updateLocation()
                    if (!hasLocationPermission() && elapsed > 8000) {
                        statusText.text = "学校需要精确定位。请在系统应用权限中允许定位，或查看网页。"
                        requestNeededPermissions()
                    } else if (elapsed > 12000 && System.currentTimeMillis() - lastReloadAt > 60000) {
                        lastReloadAt = System.currentTimeMillis()
                        webView.reload()
                    }
                } else {
                    // 定位已就绪/无需等待：恢复键盘、关闭定位转圈，并显示当前经纬度
                    panelTitleText.text = "签到就绪"
                    panelTitleText.setTextColor(TEXT)
                    panelKeyGrid?.reveal(true)
                    panelCodeDisplay.reveal(true)
                    statusText.text = if (loc) "定位已就绪 · 输入 4 位签到码后自动提交" else "输入 4 位签到码后自动提交"
                    updateLocation()
                }
                maybeAutoListen()
                }
            }
            else -> {
                signReady = false
                prevSigned = false
                signPageFirstSeenAt = 0L
                if (!resultWaiting && !signResultShown) {
                    statusText.text = loginNotice ?: if (login.verified) "正在打开签到页…" else "正在检查登录状态…"
                }
            }
        }
    }

    /** 已登录但不在签到页时，导航回签到页；已签到成功（prevSigned）则绝不重载，避免冲掉完成状态 */
    private fun gotoSignPageIfNeeded() {
        if (prevSigned) return
        // 站点路由会把 JS 改的 hash 拉回课表，必须整页导航 #/sign/in（SPA 从签到页初始化）；
        // 已登录但不在签到页（含认证回跳后 URL 无 #/ 片段或停在课表/根路由）→ 整页导航回签到页；
        // 只在 probe ok（登录成功、页面加载完成）时调用，不会循环
        val u = webView.url ?: ""
        if (LoginSession.isSite(u) && !u.contains("#/sign/")) {
            webView.loadUrl(SignInjector.HOME_URL)
        }
    }

    // ------------------------------------------------------------------ 签到码输入

    private fun submitCode(code: String, source: String = SignRecord.METHOD_MANUAL, asrText: String = "", asrNote: String = "") {
        if (previewActive || submission != null || invalidShown || signResultShown || isPaused || !code.matches(Regex("[0-9]{4}"))) return
        if (!signReady || !LoginSession.isSite(webView.url)) {
            manualCode = ""
            updatePanelDisplay()
            toast("签到页尚未就绪，请稍候再输入")
            return
        }
        filling = true
        stopListening()
        val current = SignAttempt(code, source, System.currentTimeMillis(),
            android.os.SystemClock.elapsedRealtime(), asrText, asrNote)
        submission = current
        handler.postDelayed({
            if (submission === current && !isDestroyed && !isPaused) timeoutSign()
        }, 13000)
        opLog("提交", "正在提交（${if (source == SignRecord.METHOD_VOICE) "语音" else "手动"}）")
        statusText.text = "正在向网页填写签到码…"
        addSpeechInfo("输入", "自动输入 $code")
        // 弹窗显示进度，底层键盘仅锁定，不改变布局。
        beginCodeFeedback(code)
        evalJs(SignInjector.jsFillCode(code)) { pollFillResult(current, 0) }
    }

    private fun pollFillResult(current: SignAttempt, attempt: Int) {
        if (current !== submission || !filling || isDestroyed) return
        if (android.os.SystemClock.elapsedRealtime() - current.elapsedStart > 8000) {
            if (!isPaused) timeoutSign()
            return
        }
        if (isPaused) {
            handler.postDelayed({ pollFillResult(current, attempt) }, 500)
            return
        }
        if (!LoginSession.isSite(webView.url)) return
        evalJs(SignInjector.JS_CHECK_FILL) { res ->
            if (current !== submission || !filling || isDestroyed) return@evalJs
            when {
                res == "ok" -> {
                    filling = false
                    statusText.text = "正在签到"
                    addSpeechInfo("输入", "自动输入 ${current.code} 完成，等待签到结果")
                    opLog("提交", "网页已确认输入（第${attempt}次检查）")
                    showResultWaiting()
                }
                res != null && res.startsWith("fail:") -> {
                    // 页面可能已跳 #/sign/in/detail（盲输触发提交后键盘消失，count 检查失真）
                    // → 实际已签到成功，不判失败：静默收尾，成功覆盖页由 URL 检测的 onSignSucceeded 负责
                    val u = webView.url ?: ""
                    if (u.contains("#/sign/in/detail") || signResultShown) {
                        filling = false
                        showResultWaiting("正在核对签到结果")
                    } else {
                        filling = false
                        finishSubmission(SignRecord.STATUS_INJECT_FAIL)
                        val reason = res.removePrefix("fail:")
                        statusText.text = "网页未确认输入，请点「查看网页」手动签到"
                        addSpeechInfo("输入", "自动输入失败：$reason")
                        DebugLog.warn("提交", "网页未确认输入")
                        showInvalidOverlay("未能自动填写", "网页没有确认输入。请先查看网页，必要时手动填写签到码。")
                    }
                }
                else -> handler.postDelayed({ pollFillResult(current, attempt + 1) }, 120)
            }
        }
    }

    // ------------------------------------------------------------------ 签到结果判定与覆盖页

    private fun finishSubmission(status: Int, attendance: Attendance? = null) {
        val current = submission ?: return
        submission = null
        filling = false
        val course = ScheduleParser.current(scheduleCourses, current.submittedAt)
        records.save(current.record(status, System.currentTimeMillis(), currentVersion(), attendance, course)) { notice("本机记录保存失败，请检查可用空间。") }
    }

    private fun timeoutSign() {
        finishSubmission(SignRecord.STATUS_INVALID)
        showInvalidOverlay("未收到签到确认", "学校尚未返回结果。请先查看考勤记录，避免重复提交。")
        DebugLog.warn("提交", "未收到学校确认，请核对网页结果")
    }

    private fun confirmSign(data: Attendance) {
        finishSubmission(SignRecord.STATUS_SUCCESS, data)
        opLog("提交", "学校已确认签到完成")
        invalidShown = false
        invalidOverlay?.dismiss()
        endCodeFeedback()
        hideResultWaiting()
        vibrateHeavy()
        resultCourseText?.text = data.course.ifBlank { "学校已确认签到" }
        resultHoursText?.text = data.hours.ifBlank { "学时数据暂不可用" }
        resultRatioText?.text = data.ratio.ifBlank { "—" }
        resultStatsText?.text = data.stats.ifBlank { "请在学校考勤页查看统计" }
        showSignResultOverlay()
    }

    private fun showResultWaiting(message: String = "正在确认签到结果") {
        submissionMessage(message)
        if (resultWaiting) return
        resultWaiting = true
    }

    /** 结果判定结束：收起转圈（键盘恢复由签到页状态机处理），大标题回到就绪文案 */
    private fun hideResultWaiting() {
        resultWaiting = false
        loadingBar?.reveal(false)
        panelTitleText.text = if (signReady) "签到就绪" else "加载中"
        panelTitleText.setTextColor(if (signReady) TEXT else SUB)
    }

    private fun showInvalidOverlay(title: String, message: String) {
        if (invalidOverlay?.isShowing == true) return
        invalidShown = true
        endCodeFeedback()
        hideResultWaiting()
        vibrateDouble()
        statusText.text = title
        invalidOverlay = sheet(title, message,
            primary = "查看网页结果", cancel = "重新输入", attention = true, onCancel = {
                dismissInvalidOverlay()
                if (LoginSession.isSite(webView.url) && webView.url?.contains("#/sign/in/detail") == true) {
                    prevSigned = false
                    statusText.text = "正在重新打开签到页…"
                    webView.loadUrl(SignInjector.HOME_URL)
                }
            }) {
            dismissInvalidOverlay()
            showWebOnly()
        }
    }

    /** 关闭无效弹窗 → 恢复键盘，可重输 */
    private fun dismissInvalidOverlay() {
        invalidShown = false
        invalidOverlay?.dismiss()
        manualCode = ""
        updatePanelDisplay()
        statusText.text = "签到就绪"
    }

    // ------------------------------------------------------------------ 签到记录留存（v3.2.0）

    /** 当前 App 版本名（记录追溯用） */
    private fun currentVersion(): String =
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    private fun showSignResultOverlay() {
        if (signResultShown) return
        signResultShown = true
        if (!previewActive) {
            prevSigned = true
            signReady = false
            panelCodeDisplay.visibility = View.GONE
        }
        successTitle.text = if (previewActive) "演示 · 签到成功" else "签到成功"
        resultLoadingBar?.visibility = View.GONE
        val ov = resultOverlay ?: return
        (ov.getChildAt(0) as? ScrollView)?.scrollTo(0, 0)
        ov.animate().cancel()
        ov.alpha = 0f
        ov.visibility = View.VISIBLE
        ov.animate().alpha(1f).setDuration(220).setInterpolator(easeOut).start()
        successCard.animate().cancel()
        successCard.translationY = dp(26).toFloat()
        successCard.scaleX = .93f
        successCard.scaleY = .93f
        successCard.animate().translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(325).setInterpolator(easeOut).start()
        successBadge.animate().cancel()
        successBadge.scaleX = .54f
        successBadge.scaleY = .54f
        successBadge.alpha = 0f
        successBadge.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(75)
            .setDuration(305).setInterpolator(android.view.animation.OvershootInterpolator(1.5f)).start()
        celebration.play()
    }

    private fun dismissSignResultOverlay() {
        if (!signResultShown) return
        signResultShown = false
        celebration.stop()
        resultOverlay?.let { ov ->
            ov.animate().cancel()
            ov.animate().alpha(0f).setDuration(180).withEndAction {
                if (!signResultShown) ov.visibility = View.INVISIBLE
            }.start()
        }
        successCard.animate().translationY(dp(20).toFloat()).scaleX(.96f).scaleY(.96f).setDuration(180).start()
        if (previewActive) {
            previewActive = false
            return
        }
        prevSigned = false    // 允许导航回签到页
        statusText.text = "正在重新打开签到页…"
        // 无条件整页导航回签到页（不依赖 URL 判断——前端 SPA 可能 hash 已变但视图未切，卡在 detail 导致面板一直加载）。
        // 正在 SSO 登录页则打断登录流程，不动。
        val u = webView.url ?: ""
        if (!LoginSession.isAuth(u)) {
            webView.loadUrl(SignInjector.HOME_URL)
        }
    }

    // ------------------------------------------------------------------ 版本更新检测

    /** 开屏静默检查更新：不阻塞主流程，有更新在设置旁显示红色"更新"徽标，失败显示"检查失败"。
     *  检查中与无更新时徽标隐藏；UpdateChecker 内部自动重试 3 次 + API/重定向双路径降级，只有最终失败才回调 */
    private fun checkUpdateSilent() {
        if (updateChecked) return
        updateChecked = true
        updateBadge?.visibility = View.GONE   // 检查开始先隐藏，避免上次"检查失败"残留
        val current = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
        UpdateChecker.check(current) { result ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { info ->
                    if (info != null) {
                        updateInfo = info
                        updateBadge?.text = "更新"
                        updateBadge?.setTextColor(0xFFFFFFFF.toInt())
                        updateBadge?.background = roundedBg(0xFFE5484D.toInt(), 10)
                        updateBadge?.visibility = View.VISIBLE
                        opLog("更新", "发现新版本 v${info.version}（当前 $current）")
                    } else {
                        updateBadge?.visibility = View.GONE
                        opLog("更新", "已是最新版本（$current）")
                    }
                }.onFailure { e ->
                    updateInfo = null
                    updateBadge?.text = "检查失败"
                    updateBadge?.setTextColor(0xFF8B949E.toInt())
                    updateBadge?.background = roundedBg(0xFF2D333B.toInt(), 10)
                    updateBadge?.visibility = View.VISIBLE
                    DebugLog.warn("更新", "检查更新失败")
                }
            }
        }
    }

    private fun onUpdateBadgeClick() {
        val info = updateInfo
        fun releases() {
            val url = info?.htmlUrl?.takeIf { it.startsWith("https://github.com/") }
                ?: "https://github.com/xinl0707/HDU-skl-quicksign/releases"
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                .onFailure { notice("未找到可打开链接的应用") }
        }
        if (info == null) {
            sheet("暂时无法检查更新", "请检查网络连接，或前往 GitHub 查看已发布的版本。",
                choices = listOf("查看发布页" to ::releases), primary = "重新检查") {
                updateChecked = false
                checkUpdateSilent()
            }
        } else {
            sheet("发现新版本 ${info.version}", Markdown.toSpanned(info.changelog.ifEmpty { "请前往发布页查看更新详情。" }),
                primary = "前往下载", cancel = "稍后", action = ::releases)
        }
    }

    // ------------------------------------------------------------------ 语音识别

    /** 小米 MIMO 云端持续切片引擎：持续录音，每 3 秒上传最近 10 秒（重叠 7 秒）；ASR 转写后在本地匹配 */
    private fun startMimoListening() {
        stopListeningQuiet()
        val key = credStore.mimoApiKey() ?: return
        opLog("监听", "开始语音识别")
        // ASR 专用模型纯转写，本地四步算法提取签到码（不调用大模型）
        val engine = MiMoSpeechEngine(key, credStore.mimoBaseUrl(), credStore.mimoAsrModel())
        mimoEngine = engine
        listening = true
        startWaveAnim()   // 声波条：监听中波形起伏（隐式录音指示）
        mimoSliceCount = 0
        // 监听代际：本次监听的唯一编号；旧代际（上一轮监听）残留回调一律丢弃
        mimoEpoch++
        val epoch = mimoEpoch
        // 状态栏不再显示监听/识别状态（用户要求左下角保持干净）
        engine.start(object : MiMoSpeechEngine.Callback {
            override fun onState(text: String) {
                if (epoch != mimoEpoch || !listening) return   // 旧代际残留，丢弃
                if (text.contains("监听")) addSpeechInfo("MIMO", "开始持续监听…（每 3 秒切片、最近 10 秒）")
            }

            /** 实时振幅回调：直接写入声波条驱动值（0~1），由 startWaveAnim 平滑后驱动 7 根条 */
            override fun onAmplitude(level: Float) {
                if (epoch != mimoEpoch || !listening) return
                waveLevel = level
            }

            override fun onResult(text: String) {
                if (epoch != mimoEpoch || !listening || filling) return   // 旧代际残留/已停止/正在输码，一律丢弃
                mimoSliceCount++
                val clean = text.trim()
                if (clean.isEmpty()) {
                    addSpeechInfo("MIMO", "切片 $mimoSliceCount 识别结果：空")
                    return
                }
                addSpeechInfo("MIMO", "切片 $mimoSliceCount 转写：$clean")
                // 本地快速路径：四步提取（去噪声→数字替换→分段→取最长段），纯本地不调用大模型
                val code = SpeechCode.extract(clean)
                if (code != null) {
                    opLog("识别", "语音匹配成功")
                    submitCode(
                        code, source = SignRecord.METHOD_VOICE, asrText = clean.take(1500),
                        asrNote = "本地快速匹配：转写切片经四步提取（去噪声→数字替换→分段→取最长段）检测到签到码「$code」，直接提交"
                    )
                    return
                }
                // 未命中 → 继续监听下一切片（纯本地模式，不调用大模型）
            }

            override fun onError(message: String) {
                if (epoch != mimoEpoch || !listening) return   // 旧代际残留，丢弃
                DebugLog.warn("识别", "语音识别请求失败")
                addSpeechInfo("MIMO", "错误：$message")
                // Transient failures recover on the next slice. Fatal errors must release the recorder.
                val fatal = listOf("API Key", "麦克风", "录音", "初始化", "401", "403", "模型", "地址")
                    .any(message::contains)
                if (!fatal) return
                listenPaused = true
                stopListeningQuiet()
                toast("$message。语音已暂停，仍可手动输入。")
            }
        })
    }

    /** 自动监听：登录进入签到页后自动开始持续切片识别（仅 MIMO 引擎 + 已配 Key） */
    private fun maybeAutoListen() {
        if (previewActive) return
        if (!credStore.autoListen()) return
        if (listenPaused) return   // 用户手动暂停中：不自动拉起（离开界面再回来自动清除恢复）
        // 主界面在后台（设置页/课表/多任务/切走）：绝不启动监听——pollTick 后台仍会轮询，
        // 不加此判断会在用户切到设置页后重新拉起麦克风（曾实测在设置页说话仍被识别提交）
        if (isPaused) return
        // 只在首页键盘面板监听；切到网页/设置/课表等任何其他界面都不监听
        if (!signPanelShown) return
        if (signResultShown) return   // 签到完成覆盖页显示中不监听
        if (invalidShown) return      // 签到码无效弹窗显示中不监听（用户在查看结果/操作弹窗）
        if (listening || submission != null) return
        if (!signReady || !login.verified || !LoginSession.isSite(webView.url)) return
        if (!hasRecordPermission()) return
        // 语音识别仅 MIMO 云端引擎（系统识别已移除）：没填 API Key 就禁用语音识别
        if (credStore.mimoApiKey().isNullOrBlank()) {
            if (System.currentTimeMillis() - lastAutoListenHintAt > 15000) {
                lastAutoListenHintAt = System.currentTimeMillis()
                statusText.text = "可直接输入签到码。语音签到需先在设置中配置 API Key。"
            }
            return
        }
        startMimoListening()
    }

    private fun stopListening() {
        if (!listening) return
        opLog("监听", "停止 MIMO 语音监听（主动）")
        stopListeningQuiet()
    }

    private fun stopListeningQuiet() {
        mimoEpoch++
        try { mimoEngine?.stop() } catch (e: Exception) {}
        mimoEngine = null
        listening = false
        stopWaveAnim()
    }

    // ------------------------------------------------------------------ 声波条（录音指示）

    /** 启动波形动画：7 条竖条跟随真实麦克风振幅（引擎 onAmplitude 回调），
     *  每条显示不同时刻的振幅（右侧最新、左侧滞后），形成声波流动观感；静音时安静低落 */
    private fun startWaveAnim() {
        if (waveAnim != null) return
        waveBars.forEach { it.background = roundedBg(ACCENT, 100); it.alpha = 1f }
        waveSmooth = 0f
        java.util.Arrays.fill(waveHistory, 0f)
        waveHistPos = 0
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1000
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                // 平滑振幅（新值 30% + 旧值 70%），抹平单帧毛刺
                waveSmooth = waveSmooth * 0.7f + waveLevel * 0.3f
                waveHistory[waveHistPos] = waveSmooth
                waveHistPos = (waveHistPos + 1) % waveHistory.size
                waveBars.forEachIndexed { i, b ->
                    // 第 i 根条显示 (size-1-i) 帧前的振幅：左旧右新，声波从左向右流动
                    val lag = waveHistory.size - 1 - i
                    val idx = (waveHistPos - 1 - lag + waveHistory.size * 2) % waveHistory.size
                    val h = waveHistory[idx]
                    // 固定包络：中间两根最高、两侧递减，保持声波轮廓
                    val env = when (i) { 0, 6 -> 0.78f; 1, 5 -> 0.92f; else -> 1.05f }
                    b.scaleY = (0.08f + h * 0.92f) * env
                }
            }
        }
        anim.start()
        waveAnim = anim
    }

    /** 停止波形动画：竖条回到静止矮条（暂停/停止监听状态） */
    private fun stopWaveAnim() {
        waveAnim?.cancel()
        waveAnim = null
        waveBars.forEach { it.scaleY = 0.25f }
    }

    /** 声波条点击反馈：声波条上方一行小字淡入上浮，停留 1.8s 后淡出上移消失（替代 toast，不打断操作） */
    private fun showWaveHint(msg: String) {
        val h = waveHint ?: return
        h.text = msg
        h.removeCallbacks(waveHintTask)
        h.visibility = View.VISIBLE
        h.alpha = 0f
        h.translationY = dp(6).toFloat()
        h.animate().alpha(1f).translationY(0f).setDuration(200).start()
        h.postDelayed(waveHintTask, 1800)
    }

    /** 声波条点击：监听中 → 临时暂停（条变灰半透明静止）；暂停/未监听 → 继续监听 */
    private fun onWaveBarClick() {
        if (listening) {
            listenPaused = true
            stopListeningQuiet()
            waveBars.forEach {
                it.background = roundedBg(SUB, 100)
                it.animate().alpha(0.55f).setDuration(200).start()
            }
            opLog("监听", "声波条点击：临时暂停监听")
            showWaveHint("已暂停监听 · 点击恢复")
            return
        }
        if (!credStore.autoListen()) {
            showWaveHint("未开启自动监听 · 可在设置开启")
            return
        }
        if (!hasRecordPermission()) {
            permissionsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        if (credStore.mimoApiKey().isNullOrBlank()) {
            showWaveHint("未配置 MIMO API Key")
            return
        }
        listenPaused = false
        waveBars.forEach {
            it.background = roundedBg(ACCENT, 100)
            it.animate().alpha(1f).setDuration(200).start()
        }
        if (signPanelShown && signReady && !signResultShown && !invalidShown && !isPaused) {
            maybeAutoListen()
            showWaveHint(if (listening) "已继续监听" else "需在签到面板监听")
        } else {
            showWaveHint("回到签到面板后自动恢复监听")
        }
    }

    // ------------------------------------------------------------------ 权限

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasRecordPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** 原生定位：请求位置并在时间下方显示经纬度（N/S/E/W + 度数，原始精度） */
    private fun updateLocation() {
        if (isPaused || !signPanelShown) return
        if (!hasLocationPermission()) {
            locDisplayText?.text = "未授权定位"
            return
        }
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val provider = when {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> null
            }
            if (provider == null) {
                locDisplayText?.text = "定位服务未开启"
                return
            }
            // 节流：每 10 秒注册一次位置更新监听，避免频繁请求
            if (System.currentTimeMillis() - lastLocReqAt > 10000) {
                lastLocReqAt = System.currentTimeMillis()
                lm.requestLocationUpdates(provider, 5000L, 0f, locationListener)
            }
            // 立即显示最后已知位置
            val last = lm.getLastKnownLocation(provider)
            if (last != null) {
                locDisplayText?.text = formatLocation(last.latitude, last.longitude)
            }
        } catch (e: SecurityException) {
            lastLocReqAt = 0
            locDisplayText?.text = "定位权限已关闭，请在系统设置中开启"
        } catch (e: Exception) {
            locDisplayText?.text = "定位失败"
        }
    }

    /** 经纬度格式化：N 30.0°, E 120.7°（保留一位小数） */
    private fun formatLocation(lat: Double, lng: Double): String {
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lng >= 0) "E" else "W"
        return "$ns ${String.format(java.util.Locale.ROOT, "%.1f", Math.abs(lat))}°, $ew ${String.format(java.util.Locale.ROOT, "%.1f", Math.abs(lng))}°"
    }

    /** 定位更新回调：位置变化时刷新经纬度显示 */
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            locDisplayText?.text = formatLocation(location.latitude, location.longitude)
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private var requestedLocation = false

    private fun requestNeededPermissions() {
        if (requestedLocation || isPaused || guideOverlay?.visibility == View.VISIBLE) return
        requestedLocation = true
        permissionsLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private val permissionsLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cb = pendingGeoCallback
        val origin = pendingGeoOrigin
        if (cb != null) {
            pendingGeoCallback = null
            pendingGeoOrigin = null
            if (origin != null) cb.invoke(origin, ::webView.isInitialized && hasLocationPermission() &&
                LoginSession.isSite(origin) && LoginSession.isSite(webView.url), false)
        }
        if (permissions.any { !it.value } && guideOverlay != null &&
            (Manifest.permission.RECORD_AUDIO in permissions || !hasLocationPermission())) {
            toast("未授权，可继续设置。稍后可在系统设置中开启权限。")
        } else if (Manifest.permission.RECORD_AUDIO in permissions && !hasRecordPermission()) {
            toastOnce("no-record", "未授予麦克风权限，可手动输入签到码")
        }
        updateGuidePermState()
    }

    // ------------------------------------------------------------------ 识别信息展示

    /** 记录一条识别信息（来源标签 + 内容），展示在识别信息栏；保留最近 100 条（展开可滚动查看全部） */
    private fun addSpeechInfo(tag: String, msg: String) {
        if (speechLog.size >= 100) speechLog.removeAt(0)
        speechLog.add("[$tag] $msg")
        updateSpeechInfoRow()
        if (speechLogExpanded) speechInfoList.text = speechLog.joinToString("\n")
    }

    private fun updateSpeechInfoRow() {
        val latest = speechLog.lastOrNull() ?: "暂无"
        speechInfoRow.text = "识别：" + latest + (if (speechLogExpanded) " · 点按收起" else " · 点按展开")
        if (!speechLogExpanded) speechInfoList.text = speechLog.joinToString("\n")
    }

    // ------------------------------------------------------------------ 工具

    private fun toast(msg: String) {
        notice(msg)
    }

    private fun toastOnce(key: String, msg: String) {
        val now = System.currentTimeMillis()
        if (key == lastToastKey && now - lastToastAt < 3000) return
        lastToastKey = key
        lastToastAt = now
        toast(msg)
    }

    /** 操作记录（不受调试开关限制，始终写入，便于回溯关键操作） */
    private fun opLog(tag: String, msg: String) {
        DebugLog.info(tag, msg)
    }
}