package dev.xinl0707.quicksign

import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.addCallback
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import android.widget.TextView

/**
 * 设置页 v4.0（账号与安全 / 签到与语音 / 课表 / 外观 / 运行与诊断 / 关于应用）。
 * 设计语言：iOS 式分组 + Tesla 式克制深色 + 主题色只出现在该出现的地方。
 * 交互约定：Switch 替代 CheckBox、底部浮层替代 Toast、底部提示卡处理失败、
 * 自绘弹层替代系统 AlertDialog、主题卡/开关带轻震动反馈、高级配置默认折叠。
 */
class SettingsActivity : ComponentActivity() {

    private val guideLocation = androidx.compose.runtime.mutableStateOf(false)
    private val guideMic = androidx.compose.runtime.mutableStateOf(false)
    private val guidePermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { updateGuidePermissions() }

    private fun updateGuidePermissions() {
        guideLocation.value = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        guideMic.value = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    override fun onResume() {
        super.onResume()
        updateGuidePermissions()
    }

    private var section = 0
    private lateinit var credStore: CredentialStore
    private lateinit var nameInput: EditText
    private lateinit var userInput: EditText
    private lateinit var passInput: EditText
    private lateinit var mimoKeyInput: EditText
    private lateinit var mimoUrlInput: EditText
    private lateinit var mimoAsrInput: EditText
    private lateinit var scheduleStatusText: TextView
    private lateinit var logText: TextView
    private lateinit var rootFrame: FrameLayout

    private val handler = Handler(Looper.getMainLooper())
    private var icsPickRequested = false   // 防止系统文件选择器返回时 activity 已重建导致重复读取

    // 深色模式跟随系统；配色按「界面风格 × 深浅」从 ThemePalette 取
    private val isNight by lazy { systemNightMode() }

    private val palette: ThemePalette.Palette by lazy { ThemePalette.palette(themeStyle(), isNight) }
    private val ACCENT: Int get() = palette.accent
    private val BG: Int get() = palette.bg
    private val CARD: Int get() = palette.card
    private val TEXT: Int get() = palette.text
    private val SUB: Int get() = palette.sub
    private val LIGHT: Int get() = palette.light
    private val HINT: Int by lazy { if (isNight) 0xFF6B7078.toInt() else 0xFF9AA0A8.toInt() }
    private val LOG_INFO: Int by lazy { if (isNight) 0xFF9FB4D0.toInt() else 0xFF4A6FA5.toInt() }
    private val LOG_WARN: Int by lazy { if (isNight) 0xFFE2B93B.toInt() else 0xFFB7791F.toInt() }
    private val LOG_ERR: Int by lazy { if (isNight) 0xFFF2555A.toInt() else 0xFFD93025.toInt() }

    private val REQ_ICS = 9001

    /** 打开系统文件选择器选 .ics 课表文件（Android 11+ SAF，读文件无需存储权限） */
    private fun pickIcsFile() {
        icsPickRequested = true
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/calendar", "text/plain", "application/octet-stream"))
        }
        try {
            startActivityForResult(intent, REQ_ICS)
        } catch (e: Exception) {
            icsPickRequested = false
            snack("无法打开文件选择器：" + (e.message ?: ""))
        }
    }

    /** 导入后的状态展示：已导入门数 / 未导入 */
    private fun refreshScheduleStatus() {
        val ics = credStore.scheduleCacheIcs()
        if (ics.isNullOrBlank()) {
            scheduleStatusText.text = "尚未导入课表"
            scheduleStatusText.setTextColor(LOG_ERR)
        } else {
            scheduleStatusText.text = "正在读取课表…"
            lifecycleScope.launch {
                val count = withContext(Dispatchers.Default) { ScheduleParser.parse(ics).size }
                if (credStore.scheduleCacheIcs() == ics) {
                    scheduleStatusText.text = if (count > 0) "已导入 $count 节课" else "课表中没有有效课程，请重新导入"
                }
            }
            scheduleStatusText.setTextColor(ACCENT)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ICS) {
            if (resultCode == Activity.RESULT_OK && data?.data != null) {
                importIcs(data.data!!)
            } else {
                icsPickRequested = false
            }
        }
    }

    /** 读取所选 ICS 文件内容并保存（固定保存，离线使用；主界面面板会解析显示当前课程） */
    private fun importIcs(uri: Uri) {
        icsPickRequested = false
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        val text = StringBuilder()
                        val buffer = CharArray(8192)
                        while (true) {
                            val n = reader.read(buffer)
                            if (n < 0) break
                            if (text.length + n > 2_000_000) return@use null
                            text.append(buffer, 0, n)
                        }
                        val data = text.toString()
                        data to ScheduleParser.parse(data).size
                    }
                }.getOrNull()
            }
            if (loaded == null || loaded.second == 0) {
                snack("无法读取有效课程，请检查 ICS 文件大小和格式。原课表已保留。")
                return@launch
            }
            credStore.setScheduleCacheIcs(loaded.first)
            scheduleStatusText.text = "已导入 ${loaded.second} 节课"
            scheduleStatusText.setTextColor(ACCENT)
            DebugLog.info("设置", "已导入 ${loaded.second} 节课")
            snack("课表已更新，共 ${loaded.second} 节课")
        }
    }

    private val reports = LogExport(this)

    override fun onSaveInstanceState(outState: Bundle) {
        reports.save(outState)
        outState.putInt("section", section)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reports.restore(savedInstanceState)
        section = savedInstanceState?.getInt("section")?.coerceIn(0,4) ?: 0
        credStore = CredentialStore(this)
        buildUi()
        onBackPressedDispatcher.addCallback(this) {
            closeSettings()

        }
    }

    private fun closeSettings() {
        if (!accountDirty || (userInput.text.isNotBlank() && passInput.text.isNotEmpty())) {
            finish()
            return
        }
        sheet("账号信息尚未填完", "学号和密码需要一起保存。放弃修改将保留原账号。",
            primary = "放弃修改", cancel = "继续填写", destructive = true) { finish() }

    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------- 基础绘制工具

    private fun dp(v: Number): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun roundedBg(color: Int, radius: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(color)
        }

    /** 震动反馈（紧实短促：系统预定义点击效果走系统触觉引擎；旧版 createOneShot + DEFAULT_AMPLITUDE 振幅偏弱发"松"） */
    private fun vibrate() {
        try {
            val v = getSystemService(Vibrator::class.java) ?: return
            if (!v.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= 29) {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else if (Build.VERSION.SDK_INT >= 26) {
                // 低版本无预定义效果：满振幅 + 极短时长模拟干脆点击
                v.vibrate(VibrationEffect.createOneShot(25, 255))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(20)
            }
        } catch (e: Exception) {}
    }

    private fun button(label: String, bg: Int, fg: Int, big: Boolean = false, radius: Int = 14): TextView =
        TextView(this).apply {
            text = label
            textSize = if (big) 15f else 13f
            setTextColor(if (bg == ACCENT) palette.onAccent else fg)
            gravity = Gravity.CENTER
            background = roundedBg(bg, radius)
            minHeight = dp(if (big) 48 else 44)
            setPadding(dp(14), 0, dp(14), 0)
            isClickable = true
        }

    private fun label(text: String, size: Float = 13f, color: Int = SUB): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun blockTitle(text: String): TextView = label(text, 15f, TEXT).apply {
        setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
    }

    /** 圆角输入框（深色下文字/提示配色适配；聚焦时主题色描边 + 淡光晕） */
    private fun edit(hint: String, singleLine: Boolean = true, password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            inputType = if (password)
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else if (singleLine)
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
            else
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            textSize = 15f
            setTextColor(TEXT)
            setHintTextColor(HINT)
            background = roundedBg(LIGHT, 14)
            minimumHeight = dp(48)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            // 聚焦态：主题色描边 + 恢复常态
            onFocusChangeListener = View.OnFocusChangeListener { v, has ->
                val bg = roundedBg(LIGHT, 14)
                if (has) bg.setStroke(dp(2), ACCENT)
                v.background = bg
            }
        }

    /** 分块卡片容器（圆角背景 + 内边距，视觉分组；标题行带主题色条） */
    private fun block(title: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg(CARD, 18)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        val titleRow = LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(View(this@SettingsActivity).apply {
            background = roundedBg(ACCENT, 100)
        }, LinearLayout.LayoutParams(dp(4), dp(16)))
        titleRow.addView(blockTitle(title), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        addView(titleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) })
    }

    private fun snack(msg: String) = notice(msg)
    private fun warn(title: String, msg: String) {
        sheet(title, msg, primary = "知道了", cancel = null)
    }
    private fun sheetMenu(title: String, items: List<Pair<String, () -> Unit>>) {
        sheet(title, choices = items)
    }
    private fun help(title: String, text: String) = warn(title, text)
    private fun showDisclaimer() {
        sheet("免责声明", Markdown.toSpanned(Disclaimer.TEXT_TEMPLATE.replace("__VER__", appVersion())),
            primary = "关闭", cancel = null)
    }

    private fun appVersion(): String =
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }

    // ---------------------------------------------------------------- 页面构建

    private fun buildUi() {
        DebugLog.info("设置", "打开设置页")

        // 状态栏/导航栏配色跟随主题风格，内容避开系统栏（edge-to-edge 适配）
        styleSystemBars(isNight)

        // 根容器：浮层（snack/警示卡/弹层）都挂在这层之上
        rootFrame = FrameLayout(this).apply { setBackgroundColor(BG); fitsSystemWindows = true }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(BG)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(32))
        }
        scroll.addView(root)
        val frame = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rootFrame.addView(frame, FrameLayout.LayoutParams(-1, -1))

        // Fixed header above the settings navigation.
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        run {
            val backBtn = TextView(this).apply {
                text = "‹"
                contentDescription = "返回签到页"
                textSize = 22f
                setTextColor(TEXT)
                gravity = Gravity.CENTER
                background = roundedBg(CARD, 100)
                setPadding(0, 0, 0, dp(2))
                isClickable = true
            }
            backBtn.setOnClickListener { closeSettings() }
            titleRow.addView(backBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        titleRow.addView(label("设置", 26f, TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(dp(12), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(label("自动保存", 13f, SUB))
        titleRow.setPadding(dp(18), dp(10), dp(20), dp(10))
        frame.addView(titleRow)

        // ========== 账号与安全 ==========
        val accountBlock = block("账号与安全")
        accountBlock.addView(label("学号与密码填完整后自动加密保存在本机。更换学号时需重新输入密码。", 13f, SUB).apply {

            setLineSpacing(0f, 1.15f)
            setPadding(0, 0, 0, dp(12))
        })
        accountBlock.addView(label("姓名（选填）", 13f, SUB))
        nameInput = edit("请输入姓名").apply {
            filters = arrayOf(android.text.InputFilter.LengthFilter(30))
            setText(credStore.displayName())
        }
        accountBlock.addView(nameInput, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(4)
            bottomMargin = dp(10)
        })
        accountBlock.addView(label("学号（数字杭电账号）", 13f, SUB))
        userInput = edit("请输入学号").apply { setText(credStore.username() ?: "") }
        accountBlock.addView(userInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        accountBlock.addView(label("密码", 13f, SUB), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) })
        val passRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        passInput = edit("请输入密码", password = true).apply { setText(credStore.password() ?: "") }
        autoSave(nameInput)
        autoSave(userInput)
        autoSave(passInput)
        passRow.addView(passInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val eyeBtn = TextView(this).apply {
            text = "显示"
            textSize = 12f
            setTextColor(ACCENT)
            gravity = Gravity.CENTER
            background = roundedBg(LIGHT, 100)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isClickable = true
        }
        eyeBtn.setOnClickListener {
            val show = passInput.inputType == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            passInput.inputType = if (!show)
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            else
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            eyeBtn.text = if (!show) "隐藏" else "显示"
            passInput.setSelection(passInput.text.length)
        }
        passRow.addView(eyeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        accountBlock.addView(passRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        accountBlock.addView(switchRow("自动登录", "会话过期时自动填写并提交一次，验证码需手动完成", credStore.autoLogin()) { credStore.setAutoLogin(it) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(6) })
        run {
            accountBlock.addView(linkRow("重新登录", "清除主账号网页会话，保留已保存的账号和签到记录") {
                if (accountDirty && (userInput.text.isBlank() || passInput.text.isEmpty())) {
                    snack("请先填写完整的学号和密码。")
                    return@linkRow
                }
                sheet("重新登录数字杭电？", "将清除主账号的网页会话，下次进入签到页时重新认证。已保存的账号和记录不受影响。",
                    primary = "重新登录") {

                        credStore.setSessionReset(true)
                        finish()
                    }
            })
        }
        root.addView(accountBlock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // ========== 签到与语音 ==========
        val voiceBlock = block("签到与语音")
        voiceBlock.addView(switchRow("自动语音监听", "进入签到页自动开始监听", credStore.autoListen()) { c -> credStore.setAutoListen(c) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        voiceBlock.addView(switchRow("主页识别日志", "开发者选项 · 签到页显示识别过程", credStore.showSpeechInfo()) { c -> credStore.setShowSpeechInfo(c) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // MIMO 高级配置折叠组
        val mimoCollapse = collapsible("MIMO 高级配置", "语音识别引擎：Xiaomi-MIMO（云端）", listOf(
            "API Key" to "请到 mimo.mi.com 控制台注册获取；左下角填入邀请码 ZPAF4Y 可领 10 元免费额度",
            "接口地址" to "默认 https://api.xiaomimimo.com/v1，一般无需修改",
            "ASR 转写模型" to "语音转写专用模型（约 3 秒切片）",
            "LLM 判断模型" to "对转写片段做综合判断、提取四位签到码的模型"
        )) { content ->
            // API Key（密码态 + 显示切换）
            content.addView(label("API Key", 13f, SUB))
            val keyRow = LinearLayout(this@SettingsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            mimoKeyInput = edit("sk-xxx", password = true).apply {
                setText(credStore.mimoApiKey() ?: "")
                textSize = 14f
            }
            autoSave(mimoKeyInput)
            keyRow.addView(mimoKeyInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val showKey = TextView(this@SettingsActivity).apply {
                text = "显示"
                textSize = 12f
                setTextColor(ACCENT)
                gravity = Gravity.CENTER
                background = roundedBg(LIGHT, 100)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isClickable = true
            }
            showKey.setOnClickListener {
                val show = mimoKeyInput.inputType == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                mimoKeyInput.inputType = if (!show)
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                else
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                showKey.text = if (!show) "隐藏" else "显示"
                mimoKeyInput.setSelection(mimoKeyInput.text.length)
            }
            keyRow.addView(showKey, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) })
            content.addView(keyRow, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })
            // 接口地址 / ASR / LLM
            content.addView(label("接口地址", 13f, SUB), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
            mimoUrlInput = edit("接口地址").apply { setText(credStore.mimoBaseUrl()); textSize = 13f }
            autoSave(mimoUrlInput)
            content.addView(mimoUrlInput, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })
            content.addView(label("ASR 转写模型", 13f, SUB), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) })
            mimoAsrInput = edit("ASR 转写模型").apply { setText(credStore.mimoAsrModel()); textSize = 13f }
            autoSave(mimoAsrInput)
            content.addView(mimoAsrInput, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })
        }
        voiceBlock.addView(mimoCollapse, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        root.addView(voiceBlock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // ========== 课表 ==========
        val scheduleBlock = block("课表")
        scheduleBlock.addView(switchRow("隐藏课表", "隐藏首页课程卡片，保留已导入的课表", credStore.hideSchedule()) {
            credStore.setHideSchedule(it)
        })
        val schedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        scheduleStatusText = TextView(this).apply {
            textSize = 13f
            setTextColor(ACCENT)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }
        schedRow.addView(scheduleStatusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val importBtn = button("导入课表 (.ICS)", LIGHT, ACCENT, radius = 16)
        importBtn.setOnClickListener { pickIcsFile() }
        schedRow.addView(importBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })
        scheduleBlock.addView(schedRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        scheduleBlock.addView(label("杭电助手 → 课表 → 订阅课表，下载 ICS 文件后导入", 11f, SUB),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4) })
        refreshScheduleStatus()
        root.addView(scheduleBlock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // ========== 外观 ==========
        val styleBlock = block("外观")
        styleBlock.addView(label("选择界面风格", 13f, SUB))
        // 主题 2×3 网格（5 主题 → 3 + 2 两行）；切换主题只重建网格容器，不动块内其它视图
        val gridContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun buildStyleGrid() {
            gridContainer.removeAllViews()
            val styles = ThemePalette.STYLES
            val cur = themeStyle()
            val gridRows = mutableListOf<LinearLayout>()
            for (i in styles.indices) {
                if (i % 3 == 0) {
                    gridRows.add(LinearLayout(this@SettingsActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    })
                }
                val s = styles[i]
                val sel = s == cur
                val style = ThemePalette.palette(s, isNight)
                val accent = style.accent
                val card = LinearLayout(this@SettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = roundedBg(if (sel) accent else LIGHT, 18)
                    elevation = if (sel) dp(3).toFloat() else 0f
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                    isClickable = true
                }
                card.addView(View(this@SettingsActivity).apply {
                    background = roundedBg(if (sel) style.onAccent else accent, 100)
                }, LinearLayout.LayoutParams(dp(32), dp(32)))
                card.addView(label(ThemePalette.styleLabel(s), 11f, if (sel) style.onAccent else TEXT).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(0), dp(6), dp(0), dp(0))
                    setSingleLine(true)
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ))
                card.setOnClickListener {
                    if (s == cur) return@setOnClickListener
                    vibrate()
                    if (runCatching { changeLauncherStyle(s) }.isFailure) {
                        snack("桌面图标切换失败，请稍后重试")
                        return@setOnClickListener
                    }
                    getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putString(ThemePalette.KEY_STYLE, s).apply()
                    DebugLog.info("设置", "切换主题风格为「${ThemePalette.styleLabel(s)}」")
                    recreate()
                }
                val row = gridRows.last()
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                if (row.childCount > 0) lp.leftMargin = dp(8)
                row.addView(card, lp)
            }
            for (r in gridRows) {
                gridContainer.addView(r, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (gridContainer.childCount > 0) topMargin = dp(8) })
            }
        }
        styleBlock.addView(gridContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        buildStyleGrid()
        styleBlock.addView(label("深色模式随系统切换，桌面图标可能稍后刷新", 11f, SUB), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) })
        styleBlock.addView(switchRow("隐藏首页底部状态显示", null, credStore.hideStatusBar()) { c ->
            credStore.setHideStatusBar(c)
            snack("已保存")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(4) })
        root.addView(styleBlock, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })

        // ========== 关于与调试 ==========
        val aboutBlock = block("运行与诊断")
        aboutBlock.addView(label("仅保留当前进程最近 1,000 条日志。遇到登录问题，请在关闭应用前导出登录诊断。", 13f, SUB).apply {
            setLineSpacing(0f, 1.2f)
            setPadding(0, 0, 0, dp(6))
        })
        aboutBlock.addView(switchRow("实时预览", "显示最近 150 条，不影响记录和导出", credStore.debugEnabled()) { checked ->
            credStore.setDebugEnabled(checked)
            logText.reveal(checked)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // 日志区：等宽字体 + 等级着色（I 信息青 / W 警告黄 / E 错误红）
        logText = TextView(this).apply {
            textSize = 11f
            setTextIsSelectable(true)
            setTextColor(SUB)
            visibility = if (credStore.debugEnabled()) View.VISIBLE else View.GONE
            background = roundedBg(LIGHT, 12)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            typeface = android.graphics.Typeface.MONOSPACE
            setLineSpacing(0f, 1.1f)
            movementMethod = android.text.method.ScrollingMovementMethod()
            isVerticalScrollBarEnabled = true
        }
        aboutBlock.addView(logText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(180)
        ).apply { topMargin = dp(6) })
        // 将清空与导出操作分开，避免误触。
        val clearRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val clearBtn = TextView(this).apply {
            text = "清空日志"
            minimumHeight = dp(44)
            textSize = 13f
            setTextColor(SUB)
            gravity = Gravity.CENTER
            background = roundedBg(LIGHT, 100)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = true
        }
        clearBtn.setOnClickListener {
            sheet("清空运行日志？", "清空后无法恢复。签到记录和已导出的文件不受影响。", primary = "清空日志", destructive = true) {

                    DebugLog.clear()
                    logText.text = ""
                    snack("运行日志已清空")
                }
        }
        clearRow.addView(clearBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        aboutBlock.addView(clearRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        // 导出 + 弹窗测试 双按钮行
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val exportBtn = button("导出日志", ACCENT, 0xFFFFFFFF.toInt(), big = true, radius = 16)
        exportBtn.setOnClickListener { reports.chooseScope() }
        btnRow.addView(exportBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val testBtn = button("动画测试", LIGHT, ACCENT, radius = 16)
        testBtn.setOnClickListener {
            sheetMenu("动画与弹窗测试", listOf(
                "开屏动画（重新进入主界面）" to { launchTest("splash") },
                "提交 → 等待 → 签到成功" to { launchTest("success") },
                "提交 → 等待 → 签到失败" to { launchTest("invalid") },
                "提交 → 等待 → 未收到确认" to { launchTest("waiting") },
                "底部浮层提示（本页演示）" to { snack("这是底部浮层示例，2 秒后自动消失") },
                "底部提示卡（本页演示）" to { warn("底部提示卡示例", "失败或需确认的场景使用这种卡片，需手动点「知道了」关闭。") }
            ))
        }
        btnRow.addView(testBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { marginStart = dp(8) })
        aboutBlock.addView(btnRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        root.addView(aboutBlock, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        val appInfo = block("关于应用")
        appInfo.addView(linkRow("使用引导", "重新查看签到步骤、权限和登录方式") {
            val dialog = androidx.activity.ComponentDialog(this, android.R.style.Theme_DeviceDefault_NoActionBar)
            dialog.setContentView(androidx.compose.ui.platform.ComposeView(this).apply {
                setContent { QuickSignTheme { Guide(
                    location = guideLocation.value, microphone = guideMic.value,
                    requestLocation = { guidePermissions.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
                        android.Manifest.permission.ACCESS_COARSE_LOCATION)) },
                    requestMic = { guidePermissions.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO)) },
                    done = { dialog.dismiss() }) } }
            })
            dialog.show()
        })
        // 免责声明 + 版本 行
        val disclaimerRow = linkRow("免责声明", "查看完整版（随版本更新）") { showDisclaimer() }
        appInfo.addView(disclaimerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        val versionRow = linkRow("版本 ${appVersion()}", "GitHub 仓库 · xinl0707/HDU-skl-quicksign") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/xinl0707/HDU-skl-quicksign")))
            } catch (e: Exception) { snack("无法打开链接") }
        }
        appInfo.addView(versionRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        root.addView(appInfo, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Keep input views alive while switching sections, including unfinished edits.
        val groups = listOf(listOf(accountBlock), listOf(voiceBlock), listOf(scheduleBlock),
            listOf(styleBlock), listOf(aboutBlock, appInfo))
        val labels = listOf("账号", "签到", "课表", "外观", "更多")
        val wide = resources.configuration.screenWidthDp >= 680
        val split = LinearLayout(this).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        frame.addView(split, LinearLayout.LayoutParams(-1, 0, 1f))
        val track = FrameLayout(this).apply { background = roundedBg(CARD, 22) }
        val rail = LinearLayout(this).apply {
            orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val marker = View(this).apply { background = roundedBg(ACCENT, 18) }
        track.addView(marker, FrameLayout.LayoutParams(0, 0))
        track.addView(rail, FrameLayout.LayoutParams(-1, -2))
        val nav = if (wide) ScrollView(this).apply { addView(track) }
            else HorizontalScrollView(this).apply {
                isFillViewport = true
                isHorizontalScrollBarEnabled = false
                addView(track)
            }
        split.addView(nav, LinearLayout.LayoutParams(if (wide) dp(138) else -1, if (wide) -1 else -2).apply {
            setMargins(dp(16), dp(4), if (wide) 0 else dp(16), dp(4))
        })
        split.addView(scroll, if (wide) LinearLayout.LayoutParams(0, -1, 1f) else LinearLayout.LayoutParams(-1, 0, 1f))
        val offsets = IntArray(groups.size)
        val tabs = labels.map { name ->
            label(name, 15f, TEXT).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(13), dp(8), dp(13), dp(8))
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                isFocusable = true
                rail.addView(this, if (wide) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-2, -2, 1f))
            }
        }
        fun position(animated: Boolean) {
            val tab = tabs[section]
            marker.layoutParams = FrameLayout.LayoutParams(tab.width, tab.height)
            marker.animate().cancel()
            if (animated) marker.animate().x(tab.x).y(tab.y).setDuration(240).setInterpolator(easeOut).start()
            else { marker.x = tab.x; marker.y = tab.y }
            if (nav is HorizontalScrollView) nav.smoothScrollTo(tab.left + (tab.width - nav.width) / 2, 0)
        }
        fun select(index: Int, animate: Boolean) {
            val old = section
            if (animate && old == index) { scroll.smoothScrollTo(0, 0); return }
            offsets[old] = scroll.scrollY
            section = index
            currentFocus?.let {
                getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0)
                it.clearFocus()
            }
            groups.forEachIndexed { i, views ->
                views.forEach { it.visibility = if (i == index) View.VISIBLE else View.GONE }
                tabs[i].isSelected = i == index
                tabs[i].setTextColor(if (i == index) palette.onAccent else SUB)
            }
            if (animate) {
                position(true)
                root.arrive(if (index > old) 1 else -1)
            }
            scroll.post { if (section == index) scroll.scrollTo(0, offsets[index]) }
        }
        tabs.forEachIndexed { i, tab -> tab.setOnClickListener { select(i, true) } }
        rail.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> position(false) }
        select(section, false)
        setContentView(rootFrame)

        // 日志定时刷新（1 秒）：内容未变化不重设（避免打断用户正在滚动查看的位置）
        handler.post(object : Runnable {
            override fun run() {
                if (logText.isShown && hasWindowFocus()) {
                    val dump = DebugLog.dump()
                    if (dump != logText.text.toString()) {
                        val sy = logText.scrollY
                        logText.text = colorizeLog(dump)
                        logText.scrollTo(0, sy)
                    }
                }
                handler.postDelayed(this, 1000)
            }
        })
    }

    /** 链接行：左侧标题 + 右侧 ›，点击触发动作 */
    private fun linkRow(title: String, sub: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            setPadding(0, dp(8), 0, dp(8))
            isClickable = true
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title, 15f, TEXT))
        col.addView(label(sub, 11f, SUB))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(label("›", 22f, SUB).apply { setPadding(dp(6), 0, dp(2), dp(2)) })
        row.setOnClickListener { onClick() }
        return row
    }

    /** 折叠组：标题行（▾ 箭头旋转 + 标题 + 副文案）+ 可展开内容，默认折叠 */
    private fun collapsible(title: String, subtitle: String, helps: List<Pair<String, String>>, body: (LinearLayout) -> Unit): LinearLayout {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(if (isNight) 0xFF23262B.toInt() else 0xFFF3F5F7.toInt(), 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        var expanded = false
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
        }
        val arrow = TextView(this).apply {
            text = "▸"
            textSize = 14f
            setTextColor(SUB)
            setPadding(dp(4), 0, dp(8), 0)
        }
        header.addView(arrow)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title, 15f, TEXT))
        col.addView(label(subtitle, 11f, SUB))
        header.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(label("ⓘ", 14f, ACCENT).apply {
            setPadding(dp(8), 0, 0, 0)
            isClickable = true
        }.also { infoBtn ->
            infoBtn.setOnClickListener { help(title, helps.joinToString("\n") { (t, d) -> "$t：$d" }) }
        })
        val bodyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        header.setOnClickListener {
            expanded = !expanded
            vibrate()
            arrow.animate().rotation(if (expanded) 90f else 0f).setDuration(180).start()
            android.transition.TransitionManager.beginDelayedTransition(
                outer.parent as? ViewGroup ?: outer,
                android.transition.AutoTransition().apply { duration = 95; interpolator = easeOut }
            )
            bodyBox.visibility = if (expanded) View.VISIBLE else View.GONE
        }
        outer.addView(header)
        outer.addView(bodyBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        body(bodyBox)
        return outer
    }

    /** 日志着色：按行匹配 [I]/[W]/[E] 等级，给整行染对应颜色 */
    private fun colorizeLog(dump: String): Spanned {
        val sp = SpannableString(dump)
        val levelColor = mapOf('I' to LOG_INFO, 'W' to LOG_WARN, 'E' to LOG_ERR)
        try {
            for (m in Regex("(?m)^(.*)\\[([IWED])\\]\\[([^\\]]+)\\] (.*)$").findAll(dump)) {
                val level = m.groupValues[2][0]
                levelColor[level]?.let { c ->
                    sp.setSpan(ForegroundColorSpan(c), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        } catch (e: Exception) {}
        return sp
    }

    private fun launchTest(type: String) {
        AnimationPreview.request(type)
        finish()
    }

    // ---------------------------------------------------------------- 保存逻辑

    private var accountDirty = false
    private var editingName = false
    private var voiceDirty = false
    private val credSaveRunnable = Runnable { saveChanges() }

    private fun saveChanges() {
        handler.removeCallbacks(credSaveRunnable)
        if (accountDirty) {
            val user = userInput.text.toString().trim()
            val password = passInput.text.toString()
            if (user.isNotEmpty() && password.isNotEmpty()) {
                credStore.save(user, password, nameInput.text.toString())
                accountDirty = false
            }
        }
        if (voiceDirty) {
            credStore.setMimoApiKey(mimoKeyInput.text.toString().trim())
            credStore.setMimoBaseUrl(mimoUrlInput.text.toString().trim().ifEmpty { "https://api.xiaomimimo.com/v1" })
            credStore.setMimoAsrModel(mimoAsrInput.text.toString().trim())
            voiceDirty = false
        }
    }

    override fun onPause() {
        // 快速返回也要保存，不能让 onDestroy 取消最后一次修改。
        saveChanges()
        super.onPause()
    }

    private fun autoSave(view: EditText) {
        view.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (view === userInput || view === passInput || view === nameInput) {
                    if (view === userInput && !editingName && passInput.text.isNotEmpty()) {
                        passInput.text.clear()
                        nameInput.text.clear()
                        passInput.hint = "更换学号后请重新输入密码"
                    }
                    editingName = view === userInput
                    accountDirty = true
                } else {
                    voiceDirty = true
                }
                handler.removeCallbacks(credSaveRunnable)
                handler.postDelayed(credSaveRunnable, 500)
            }
        })
    }

}
