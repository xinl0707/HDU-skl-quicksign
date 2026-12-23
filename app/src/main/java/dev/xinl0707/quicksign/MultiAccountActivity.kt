package dev.xinl0707.quicksign

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.selection.toggleable
import android.widget.LinearLayout
import android.widget.FrameLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.webkit.WebViewFeature
import java.util.UUID
import kotlinx.coroutines.*

internal class MultiAccountActivity : ComponentActivity() {
    private val registry by lazy { getSharedPreferences("multi_registry", MODE_PRIVATE) }
    private val location = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[android.Manifest.permission.ACCESS_FINE_LOCATION] == true) prepare()
        else notice("请在系统设置中允许精确定位，再开始登录")
    }
    private var members by mutableStateOf<List<AccountMember>>(emptyList())
    private var selected by mutableStateOf(setOf(""))
    private var editor by mutableStateOf<AccountMember?>(null)
    private var pages by mutableStateOf<List<AccountPage>>(emptyList())
    private var shown by mutableStateOf<AccountPage?>(null)
    private var targetIds by mutableStateOf(emptySet<String>())
    private val targets get() = pages.filter { it.id in targetIds }
    private var gate: BatchGate? = null
    private var code by mutableStateOf("")
    private var submitted by mutableStateOf(false)
    private var confirming by mutableStateOf(false)
    private var foreground = false
    private val pending get() = submitted && targets.any { !it.finished }

    private suspend fun refresh() {
        members = withContext(Dispatchers.IO) {
            val ids = listOf("") + registry.getStringSet("ids", emptySet()).orEmpty().sorted()
            distinguishAccounts(ids.map {
                AccountMember(it, CredentialStore(this@MultiAccountActivity, it).username().orEmpty())
            })
        }
    }

    private fun updateIds(ids: Set<String>) {
        registry.edit().putStringSet("ids", ids - "").apply()
    }

    private var clearingMain by mutableStateOf(false)

    private fun discardUnusedProfiles() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        val keep = members.mapNotNull { CredentialStore(this, it.id).browserProfile() }.toSet()
        AccountPage.cleanOldProfiles(keep)
    }

    private fun prepare() {
        if (clearingMain || editor != null || pages.isNotEmpty() || isFinishing || selected.isEmpty()) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            notice("当前系统不支持账号隔离，请更新 Android System WebView")
            return
        }
        val chosen = members.filter { it.id in selected }
        if (chosen.size != selected.size || chosen.any { it.user.isBlank() } ||
            chosen.map { it.user.lowercase() }.distinct().size != chosen.size) {
            notice("请补全所选学号，并移除重复账号")
            return
        }
        val primary = CredentialStore(this)
        if ("" in selected && primary.needsSessionReset()) {
            clearingMain = true
            val revision = primary.credentialRevision()
            LoginSession.clearPrimary {
                clearingMain = false
                if (!isDestroyed && !isFinishing && primary.credentialRevision() == revision) {
                    primary.setSessionReset(false)
                    if (foreground) prepare()
                }
            }
            return
        }
        val opened = mutableListOf<AccountPage>()
        try {
            discardUnusedProfiles()
            chosen.forEach {
                opened.add(AccountPage(this, it.id, it.label, it.user, CredentialStore(this, it.id)))
            }
            pages = opened
            choose(selected)
        } catch (e: Exception) {
            opened.forEach { it.close() }
            notice("无法为账号建立独立会话，请更新系统 WebView 后重试")
        }
    }

    private fun choose(ids: Set<String>) {
        if (pending) return
        submitted = false
        confirming = false
        code = ""
        targetIds = ids
        gate = if (ids.isEmpty()) null else BatchGate(ids.toList())
    }

    private fun retryFailed() {
        if (!submitted || pending) return
        val failed = retryTargets(pages.associate { it.id to it.outcome })
        if (failed.isEmpty()) return
        choose(failed)
        targets.forEach { it.reload() }
    }

    private fun exitRound() {
        if (pending) return
        sheet("结束本轮？", "本轮网页将关闭。下次会先检查各账号的登录状态，过期后再登录。", primary = "结束本轮") {
            if (!pending) resetRound()
        }
    }

    private fun resetRound() {
        val old = pages
        shown = null
        pages = emptyList()
        targetIds = emptySet()
        gate = null
        code = ""
        submitted = false
        confirming = false
        old.forEach { it.close() }
    }

    private fun keyPress(key: String) {
        if (!foreground || submitted || shown != null) return
        code = when (key) {
            "clear" -> ""
            "del" -> code.dropLast(1)
            else -> code + key
        }
        if (code.length != 4) return
        val participants = targets
        val ready = participants.filter { it.canSubmit() }.map { it.id }.toSet()
        if (gate?.claim(code, ready) != true) {
            code = ""
            notice("登录状态已变化，请核对账号后重新输入")
            return
        }
        submitted = true
        confirming = true
        participants.forEach { it.submit(code) }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        pages.forEach { it.resume() }
    }
    override fun onPause() {
        foreground = false
        if (!submitted) code = ""
        pages.forEach { it.pause() }
        super.onPause()
    }
    override fun onDestroy() {
        resetRound()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            QuickSignTheme {
                LaunchedEffect(Unit) { refresh() }
                LaunchedEffect(submitted) {
                    if (submitted) {
                        delay(2400)
                        confirming = false
                    }
                }
                LaunchedEffect(pages) {
                    while (pages.isNotEmpty()) {
                        if (foreground) {
                            pages.forEach { it.tick() }
                            if (!submitted && targets.any { !it.ready }) code = ""
                        }
                        delay(450)
                    }
                }
                BackHandler(editor != null || pages.isNotEmpty()) {
                    when {
                        editor != null -> editor = null
                        confirming && pending -> confirming = false
                        shown != null -> shown = null
                        pending -> notice("正在核对签到结果，请稍候")
                        else -> exitRound()
                    }
                }
                Content()
            }
        }
    }

    private data class Panel(val item: AccountMember?, val inRound: Boolean) {
        val title get() = when {
            item == null -> if (inRound) "本轮签到" else "多账号签到"
            item.id.isEmpty() -> "编辑主账号"
            item.user.isEmpty() -> "添加账号"
            else -> "编辑账号"
        }
    }

    @Composable private fun Content() {
        val panel = Panel(editor, pages.isNotEmpty())
        val focus = LocalFocusManager.current
        val listScroll = rememberScrollState()
        LaunchedEffect(panel, shown) { focus.clearFocus(force = true) }
        val c = MiuixTheme.colorScheme
        Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(shown?.label ?: panel.title, modifier = Modifier.weight(1f),
                    label = "账号页标题") { title ->
                    Text(title, color = c.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold, fontSize = 23.sp)
                }
                Text(if (shown != null) "收起网页" else "返回", Modifier.clip(RoundedCornerShape(16.dp))
                    .background(c.primary.copy(alpha = .09f)).clickable(role = Role.Button) {
                        onBackPressedDispatcher.onBackPressed()
                    }.padding(horizontal = 18.dp, vertical = 13.dp), color = c.primary)
            }
            shown?.let { page ->
                Text(page.status, Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                    color = c.onSurfaceVariantSummary, fontSize = 14.sp)
            }
            Box(Modifier.fillMaxSize()) {
                // Keep each profile attached at full size. Only one native child can draw or take focus.
                if (pages.isNotEmpty()) key(pages) {
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
                        FrameLayout(context).apply {
                            pages.forEach { page ->
                                page.view.visibility = android.view.View.INVISIBLE
                                addView(page.view, FrameLayout.LayoutParams(-1, -1))
                            }
                        }
                    }, update = { host ->
                        pages.forEach { page ->
                            val visible = page === shown
                            val web = page.view
                            if (!visible && web.hasFocus()) {
                                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                                    ?.hideSoftInputFromWindow(web.windowToken, 0)
                                web.clearFocus()
                            }
                            web.visibility = if (visible) android.view.View.VISIBLE else android.view.View.INVISIBLE
                            if (visible) host.bringChildToFront(web)
                        }
                    })
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = shown == null, modifier = Modifier.fillMaxSize().zIndex(1f),
                    enter = slideInHorizontally(tween(245)) { -it / 7 } + fadeIn(tween(200)),
                    exit = slideOutHorizontally(tween(200)) { -it / 7 } + fadeOut(tween(165))
                ) {
                    AnimatedContent(panel, modifier = Modifier.fillMaxSize().background(c.background),
                        transitionSpec = {
                            val direction = if (targetState.item == null && !targetState.inRound) -1 else 1
                            (slideInHorizontally(tween(290)) { direction * it / 5 } + fadeIn(tween(230))) togetherWith
                                (slideOutHorizontally(tween(230)) { -direction * it / 6 } + fadeOut(tween(145)))
                        }, label = "账号页面切换") { destination ->
                        val scroll = if (destination.item == null && !destination.inRound) listScroll
                            else rememberScrollState()
                        LaunchedEffect(pending, confirming, submitted) {
                            if (destination.inRound && submitted && (!pending || !confirming)) scroll.animateScrollTo(0)
                        }
                        Column(Modifier.fillMaxSize().verticalScroll(scroll)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when {
                                destination.item != null -> Edit(destination.item)
                                destination.inRound -> Round()
                                else -> Selection()
                            }
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = shown == null && confirming && pending,
                    modifier = Modifier.fillMaxSize().zIndex(3f),
                    enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = .95f),
                    exit = androidx.compose.animation.fadeOut()
                ) {
                    Box(Modifier.fillMaxSize().zIndex(3f).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .42f))
                        .clickable { confirming = false }, contentAlignment = Alignment.Center) {
                        Column(Modifier.background(c.surfaceContainer, RoundedCornerShape(26.dp)).padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(code, color = c.primary, fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                            Text(targets.joinToString("、") { it.label }, color = c.onSurfaceContainer, fontSize = 14.sp)
                            Text("正在确认 · ${targets.count { it.finished }} / ${targets.size}", color = c.onSurfaceContainer)
                            Text("点按查看进度", color = c.onSurfaceVariantSummary, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }

    @Composable private fun Edit(item: AccountMember) {
        // The empty ID is the main account used by onboarding and Settings.
        // Keep decrypted data local to this editor, never in navigation or saved state.
        var initial by remember(item.id) { mutableStateOf<String?>(if (item.user.isBlank()) "" else null) }
        LaunchedEffect(item.id) {
            if (initial == null) initial = withContext(Dispatchers.IO) {
                val store = CredentialStore(this@MultiAccountActivity, item.id)
                if (store.username() == item.user) store.password().orEmpty() else ""
            }
        }
        val password = initial
        if (password == null) {
            Text("正在读取账号…", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            return
        }
        AccountSetup(save = { name, secret ->
            if (members.any { it.id != item.id && it.user.equals(name, ignoreCase = true) }) false
            else {
                val ids = members.map { it.id }.toSet() + item.id
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val store = CredentialStore(this@MultiAccountActivity, item.id)
                        if (store.username() != name || store.password() != secret) {
                            store.save(name, secret)
                        }
                        store.setAutoLogin(true)
                        updateIds(ids)
                    }.isSuccess
                }
                if (saved) {
                    refresh()
                    if (item.id.isNotEmpty() && item.user != name) discardUnusedProfiles()
                }
                saved
            }
        }, back = { editor = null }, done = { editor = null }, multi = true,
            initialUser = item.user, initialPassword = password)
        if (item.user.isNotBlank()) {
            GuideAction("重新登录此账号", false) {
                sheet("清除当前登录状态？", "下次需要重新认证，已保存的学号和密码会保留。", primary = "确认") {
                    val store = CredentialStore(this@MultiAccountActivity, item.id)
                    if (item.id.isEmpty()) store.setSessionReset(true)
                    else {
                        store.forgetBrowserProfile()
                        discardUnusedProfiles()
                    }
                    editor = null
                }
            }
        }
    }

    @Composable private fun AccountCheck(checked: Boolean) {
        val c = MiuixTheme.colorScheme
        val tint by animateColorAsState(if (checked) c.primary else c.onSurfaceVariantSummary.copy(alpha = .45f),
            tween(180), label = "勾选颜色")
        Box(Modifier.size(23.dp).border(2.dp, tint, CircleShape), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(checked,
                enter = scaleIn(tween(170)) + fadeIn(), exit = scaleOut(tween(140)) + fadeOut()) {
                Box(Modifier.size(23.dp).background(c.primary, CircleShape), contentAlignment = Alignment.Center) {
                    Text("✓", color = c.onPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    @Composable private fun Selection() {
        val c = MiuixTheme.colorScheme
        // The main account is always present once the registry has loaded.
        if (members.isEmpty()) {
            Text("正在读取账号…", color = c.onBackground)
            return
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("选择本次账号", Modifier.weight(1f), color = c.onBackground,
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
            AnimatedContent(selected.size, label = "已选数量") { count ->
                Text("已选 $count / ${members.size}", color = c.primary, fontSize = 14.sp)
            }
        }
        members.forEach { m -> key(m.id) {
            val checked = m.id in selected
            val shape = RoundedCornerShape(20.dp)
            val outline by animateColorAsState(c.primary.copy(alpha = if (checked) .42f else 0f),
                tween(180), label = "选中边框")
            Row(Modifier.fillMaxWidth().background(c.surfaceContainer, shape).border(1.dp, outline, shape)
                .padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clip(shape).toggleable(checked, role = Role.Checkbox) {
                    selected = if (it) selected + m.id else selected - m.id
                }.padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AccountCheck(checked)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(m.label.substringBefore(" · "), fontWeight = FontWeight.Bold,
                            color = c.onSurfaceContainer, fontSize = 16.sp)
                        Text(m.label.substringAfter(" · "), color = c.onSurfaceVariantSummary, fontSize = 14.sp)
                    }
                }
                Text("编辑", Modifier.clip(shape).clickable(role = Role.Button) { editor = m }
                    .padding(horizontal = 12.dp, vertical = 14.dp), color = c.primary)
                if (m.id.isNotEmpty()) Text("移除", Modifier.clip(shape).clickable(role = Role.Button) {
                    sheet("移除 ${m.label}？", "将移除本机保存的该账号、密码和网页会话。", primary = "移除", destructive = true) {
                        CredentialStore(this@MultiAccountActivity, m.id).clear()
                        members = distinguishAccounts(members - m)
                        selected = selected - m.id
                        updateIds(members.map { it.id }.toSet())
                        discardUnusedProfiles()
                    }
                }.padding(horizontal = 12.dp, vertical = 14.dp), color = c.error)
            }
        } }
        GuideAction("＋ 添加账号", false) { editor = AccountMember(UUID.randomUUID().toString(), "") }
        GuideAction(if (clearingMain) "正在切换账号…" else "进入所选账号（${selected.size}）", true) {
            when {
                selected.isEmpty() -> notice("请至少选择一个账号")
                "" in selected && members.firstOrNull()?.user.isNullOrBlank() -> editor = AccountMember("", "")
                checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED -> location.launch(arrayOf(
                        android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION))
                else -> prepare()
            }
        }
        Text("主账号与首页共用登录状态。其他账号独立保存，过期后再登录。仅限本人到课使用。",
            color = c.onSurfaceVariantSummary, fontSize = 14.sp, lineHeight = 21.sp)
    }

    @Composable private fun Round() {
        val c = MiuixTheme.colorScheme
        val chosen = targets
        val readyCount = chosen.count { it.ready }
        val ready = chosen.isNotEmpty() && readyCount == chosen.size
        val done = submitted && !pending
        val successes = pages.count { it.outcome == BatchOutcome.SUCCESS }
        val failures = pages.count { it.outcome?.retryable == true }
        val unknown = pages.count { it.outcome == BatchOutcome.UNKNOWN }
        val summary = "成功 $successes    失败 $failures    待核对 $unknown"
        val title = when {
            pending -> "学校确认中  ${chosen.count { it.finished }} / ${chosen.size}"
            done && successes == pages.size -> "全部签到成功"
            done && unknown > 0 -> "还有 $unknown 个账号待核对"
            done && failures > 0 -> "有 $failures 个账号未成功"
            done -> "已选账号签到成功"
            ready -> "为 ${chosen.size} 个账号输入签到码"
            chosen.isEmpty() -> "请选择本次签到账号"
            else -> "就绪 $readyCount / ${chosen.size}"
        }
        Column(Modifier.fillMaxWidth().background(c.primary.copy(alpha = .09f), RoundedCornerShape(22.dp))
            .padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            androidx.compose.animation.AnimatedContent(title, label = "签到进度") {
                Text(it, color = c.primary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            }
            Text(when {
                submitted -> summary
                ready -> "本次：" + chosen.joinToString("、") { it.label } + "。输入第 4 位后提交。"
                else -> "点网页完成验证，或取消勾选暂不参与的账号。"
            }, color = c.onBackground, lineHeight = 21.sp)
            if (submitted && pages.any { it.id !in targetIds && !it.finished })
                Text("未提交的账号保留登录状态", color = c.onSurfaceVariantSummary)
        }
        if (done && unknown > 0) Text("待核对账号不会重试。请查看学校网页，本页会继续核对迟到的结果。",
            color = c.onSurfaceVariantSummary, lineHeight = 21.sp)
        if (done && failures > 0) GuideAction("仅重试失败账号（$failures）", true) {
            retryFailed()
        }
        if (done && pages.any { !it.finished }) GuideAction("继续选择未提交的账号", false) {
            choose(pages.filter { !it.finished }.map { it.id }.toSet())
        }
        pages.forEach { p ->
            key(p) {
                val checked = p.id in targetIds
                val selectable = !submitted && !p.finished
                Row(Modifier.fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(18.dp))
                    .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val checkbox = if (selectable) Modifier.toggleable(checked, role = Role.Checkbox) {
                        if (!submitted) choose(if (it) targetIds + p.id else targetIds - p.id)
                    } else Modifier
                    Column(Modifier.weight(1f).then(checkbox).padding(5.dp)) {
                        val mark = when {
                            selectable -> if (checked) "☑  " else "☐  "
                            p.outcome == BatchOutcome.SUCCESS -> "✓  "
                            else -> ""
                        }
                        Text(mark + p.label, color = c.onSurfaceContainer, fontWeight = FontWeight.Bold)
                        val tint = when {
                            p.outcome?.retryable == true -> c.error
                            p.ready || p.outcome == BatchOutcome.SUCCESS -> c.primary
                            else -> c.onSurfaceVariantSummary
                        }
                        Text(if (!checked && !p.finished) "未选中 · ${p.status}" else p.status,
                            color = tint, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                    if (selectable && !p.ready) Text("刷新", Modifier.clickable {
                        if (!submitted) { code = ""; p.reload() }
                    }.padding(9.dp), color = c.primary)
                    Text(if (p.outcome == BatchOutcome.UNKNOWN) "核对网页" else "网页 ›",
                        Modifier.clickable {
                            if (!submitted) code = ""
                            shown = p
                        }.padding(9.dp), color = c.primary)
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(ready || pending,
            enter = expandVertically(tween(240)) + fadeIn(tween(190)),
            exit = shrinkVertically(tween(190)) + fadeOut(tween(145))) {
            val pad = remember { SignPad(this@MultiAccountActivity) { key ->
                if (!submitted && targets.isNotEmpty() && targets.all { it.ready }) {
                    window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    keyPress(key)
                }
            } }
            AndroidView(modifier = Modifier.fillMaxWidth(), factory = { context ->
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(pad.display, LinearLayout.LayoutParams(-1, -2))
                    addView(pad.grid, LinearLayout.LayoutParams(-1, -2))
                }
            }, update = {
                pad.render(code)
                for (i in 0 until pad.grid.childCount) pad.grid.getChildAt(i).isEnabled = !submitted
            })
        }
        if (!pending) GuideAction("结束本轮并返回账号列表", false) { exitRound() }
    }
}
