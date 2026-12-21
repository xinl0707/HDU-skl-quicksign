package dev.xinl0707.quicksign

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
    private data class Member(val id: String, val user: String) {
        val label get() = (if (id.isEmpty()) "主账号" else "账号") + " · " +
            if (user.isEmpty()) "未设置" else "••••" + user.takeLast(4)
    }
    private var members by mutableStateOf<List<Member>>(emptyList())
    private var selected by mutableStateOf(setOf(""))
    private var editor by mutableStateOf<Member?>(null)
    private var pages by mutableStateOf<List<AccountPage>>(emptyList())
    private var shown by mutableStateOf<AccountPage?>(null)
    private var gate: BatchGate? = null
    private var code by mutableStateOf("")
    private var submitted by mutableStateOf(false)
    private var confirming by mutableStateOf(false)
    private var foreground = false
    private val pending get() = submitted && pages.any { !it.finished }

    private suspend fun refresh() {
        members = withContext(Dispatchers.IO) {
            (listOf("") + registry.getStringSet("ids", emptySet()).orEmpty().sorted()).map {
                Member(it, CredentialStore(this@MultiAccountActivity, it).username().orEmpty())
            }
        }
    }

    private fun updateIds(ids: Set<String>) {
        registry.edit().putStringSet("ids", ids - "").apply()
    }

    private fun prepare() {
        if (pages.isNotEmpty() || isFinishing || selected.isEmpty()) return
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
        val opened = mutableListOf<AccountPage>()
        try {
            AccountPage.cleanOldProfiles()
            chosen.forEach {
                opened.add(AccountPage(this, it.id, it.label, it.user, CredentialStore(this, it.id)))
            }
            gate = BatchGate(opened.map { it.id })
            pages = opened
        } catch (e: Exception) {
            opened.forEach { it.close() }
            notice("无法为账号建立独立会话，请更新系统 WebView 后重试")
        }
    }

    private fun resetRound() {
        val old = pages
        shown = null
        pages = emptyList()
        gate = null
        code = ""
        submitted = false
        confirming = false
        old.forEach { it.close() }
    }

    private fun keyPress(key: String) {
        if (!foreground || submitted || shown != null) return
        code = when (key) {
            "清除" -> ""
            "退格" -> code.dropLast(1)
            else -> code + key
        }
        if (code.length != 4) return
        val ready = pages.filter { it.canSubmit() }.map { it.id }.toSet()
        if (gate?.claim(code, ready) != true) {
            code = ""
            notice("登录状态已变化，请核对账号后重新输入")
            return
        }
        submitted = true
        confirming = true
        pages.forEach { it.submit(code) }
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

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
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
                        if (foreground) pages.forEach { it.tick() }
                        delay(450)
                    }
                }
                BackHandler(editor != null || pages.isNotEmpty()) {
                    when {
                        editor != null -> editor = null
                        confirming && pending -> confirming = false
                        shown != null -> shown = null
                        pending -> notice("正在核对签到结果，请稍候")
                        else -> resetRound()
                    }
                }
                Content()
            }
        }
    }

    @Composable private fun Content() {
        val c = MiuixTheme.colorScheme
        Column(Modifier.fillMaxSize().background(c.background).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(shown?.label ?: "多账号签到", Modifier.weight(1f), color = c.onBackground,
                    fontWeight = FontWeight.Bold, fontSize = 23.sp)
                Text(if (shown != null) "收起网页" else "返回", Modifier.clickable {
                    onBackPressedDispatcher.onBackPressed()
                }.padding(8.dp), color = c.primary)
            }
            Box(Modifier.fillMaxSize()) {
                pages.forEach { page ->
                    key(page) {
                        AndroidView(factory = { page.view }, modifier = Modifier.fillMaxSize()
                            .zIndex(if (shown === page) 2f else 0f), update = {
                                it.importantForAccessibility = if (shown === page)
                                    android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            })
                    }
                }
                if (shown == null) {
                    key(pages.isEmpty(), editor) {
                        Column(Modifier.fillMaxSize().zIndex(1f).background(c.background)
                            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            val item = editor
                            when {
                                item != null -> Edit(item)
                                pages.isEmpty() -> Selection()
                                else -> Round()
                            }
                        }
                    }
                }
                if (shown == null && confirming && pending) {
                    Box(Modifier.fillMaxSize().zIndex(3f).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .42f))
                        .clickable { confirming = false }, contentAlignment = Alignment.Center) {
                        Column(Modifier.background(c.surfaceContainer, RoundedCornerShape(26.dp)).padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(code, color = c.primary, fontSize = 44.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                            Text("正在确认 · ${pages.size} 个账号", color = c.onSurfaceContainer)
                            Text("点按查看进度", color = c.onSurfaceVariantSummary, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }

    @Composable private fun Edit(item: Member) {
        AccountSetup(save = { name, password ->
            if (members.any { it.id != item.id && it.user.equals(name, ignoreCase = true) }) false
            else withContext(Dispatchers.IO) {
                runCatching {
                    CredentialStore(this@MultiAccountActivity, item.id).apply {
                        save(name, password)
                        setAutoLogin(true)
                        setSessionReset(item.id.isEmpty())
                    }
                    updateIds(members.map { it.id }.toSet() + item.id)
                }.isSuccess
            }.also { if (it) refresh() }
        }, back = { editor = null }, done = { editor = null }, multi = true, initialUser = item.user)
    }

    @Composable private fun Selection() {
        val c = MiuixTheme.colorScheme
        Text("仅限本人到课使用。请在网页核对学号。默认勾选主账号，可按本次需要调整。各账号登录状态相互独立。",
            color = c.onSurfaceVariantSummary, lineHeight = 22.sp)
        members.forEach { m ->
            val checked = m.id in selected
            Row(Modifier.fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(20.dp))
                .padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((if (checked) "☑  " else "☐  ") + m.label, Modifier.weight(1f)
                    .toggleable(checked, role = Role.Checkbox) {
                        selected = if (it) selected + m.id else selected - m.id
                    }.padding(vertical = 14.dp), fontWeight = FontWeight.Bold,
                    color = if (checked) c.primary else c.onSurfaceContainer)
                Text("编辑", Modifier.clickable { editor = m }.padding(9.dp), color = c.primary)
                if (m.id.isNotEmpty()) Text("移除", Modifier.clickable {
                    sheet("移除 ${m.label}？", "将删除本机保存的该账号和密码。", primary = "移除", destructive = true) {
                        CredentialStore(this@MultiAccountActivity, m.id).clear()
                        members = members - m
                        selected = selected - m.id
                        updateIds(members.map { it.id }.toSet())
                    }
                }.padding(9.dp), color = c.error)
            }
        }
        GuideAction("＋ 添加账号", false) { editor = Member(UUID.randomUUID().toString(), "") }
        GuideAction("登录所选账号（${selected.size}）", true) {
            when {
                selected.isEmpty() -> notice("请至少选择一个账号")
                "" in selected && members.firstOrNull()?.user.isNullOrBlank() -> editor = Member("", "")
                checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED -> location.launch(arrayOf(
                        android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION))
                else -> prepare()
            }
        }
        Text("登录前请确认账号。遇到验证码，请点对应账号的「网页」完成验证。退出本轮将结束独立会话。",
            color = c.onSurfaceVariantSummary, fontSize = 14.sp, lineHeight = 21.sp)
    }

    @Composable private fun Round() {
        val c = MiuixTheme.colorScheme
        val ready = pages.all { it.ready }
        val heading = when {
            pending -> "正在确认  ${pages.count { it.finished }} / ${pages.size}"
            submitted -> "本轮结束，请核对各账号结果"
            ready -> "输入四位码，自动提交给 ${pages.size} 个账号"
            else -> "登录与定位  ${pages.count { it.ready }} / ${pages.size}"
        }
        Text(heading, color = c.primary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        pages.forEach { p ->
            Row(Modifier.fillMaxWidth().background(c.surfaceContainer, RoundedCornerShape(18.dp))
                .clickable { shown = p }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.label, color = c.onSurfaceContainer, fontWeight = FontWeight.Bold)
                    Text(p.status, color = c.onSurfaceVariantSummary, fontSize = 14.sp)
                }
                Text("网页 ›", color = c.primary)
            }
        }
        if (ready || submitted) {
            Text(code, Modifier.fillMaxWidth().height(52.dp), textAlign = TextAlign.Center,
                fontSize = 34.sp, letterSpacing = 8.sp, color = c.onBackground)
            listOf("1 2 3", "4 5 6", "7 8 9", "清除 0 退格").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.split(' ').forEach { k ->
                        Text(k, Modifier.weight(1f).clip(RoundedCornerShape(17.dp)).background(c.surfaceContainer)
                            .clickable(enabled = !submitted, role = Role.Button) { keyPress(k) }
                            .padding(vertical = 14.dp), textAlign = TextAlign.Center, fontSize = 20.sp,
                            color = if (submitted) c.onSurfaceVariantSummary else c.onSurfaceContainer)
                    }
                }
            }
        }
        if (!pending) GuideAction("返回选择账号", false) { resetRound() }
    }
}
