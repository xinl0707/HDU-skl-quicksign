package dev.xinl0707.quicksign

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class GuideStep(val title: String, val summary: String) {
    START("欢迎使用上课啦", "到课后，跟着老师的报码完成签到。"),
    ACCESS("开启签到权限", "精确定位为必需权限，麦克风仅在使用语音签到时需要。"),
    TOOLS("认识签到首页", "从上到下看一遍。下方是示例，不会实际提交。"),
    MIMO("配置 MiMo 语音", "可选功能。只想手动输入时，直接跳过即可。"),
    ACCOUNT("保存账号登录", "账号信息加密保存在本机。遇到验证码时请在学校网页上完成验证。");

    companion object {
        fun restore(value: String?) = if (value == null) null else entries.find { it.name == value } ?: START
    }
}

@Composable
internal fun Guide(
    initial: GuideStep = GuideStep.START,
    location: Boolean = false, microphone: Boolean = false,
    requestLocation: (() -> Unit)? = null, requestMic: (() -> Unit)? = null,
    saveMiMo: (suspend (String, Boolean) -> Boolean)? = null,
    onStep: (GuideStep) -> Unit = {}, setup: (suspend (String, String, String) -> Boolean)? = null,
    done: () -> Unit
) {
    var current by remember { mutableStateOf(initial) }
    LaunchedEffect(location) {
        if (!location && current > GuideStep.ACCESS) {
            current = GuideStep.ACCESS
            onStep(GuideStep.ACCESS)
        }
    }
    if (current == GuideStep.START || current == GuideStep.ACCESS) WarmAccountInput()
    var savingKey by remember { mutableStateOf(false) }
    var skippedVoice by remember { mutableStateOf(false) }
    fun previous() = if (current == GuideStep.ACCOUNT && skippedVoice) GuideStep.TOOLS
        else GuideStep.entries[current.ordinal - 1]
    val colors = MiuixTheme.colorScheme
    fun move(target: GuideStep) {
        if (target == current || (current == GuideStep.ACCESS && target > current && !location)) return
        if (target == GuideStep.ACCOUNT) skippedVoice = current == GuideStep.TOOLS
        onStep(target)
        current = target
    }
    BackHandler(current != GuideStep.START) {
        if (savingKey) return@BackHandler
        move(previous())
    }
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()
        .padding(horizontal = 22.dp)) {
        Text("使用引导    ${current.ordinal + 1} / ${GuideStep.entries.size}",
            modifier = Modifier.padding(vertical = 16.dp), color = colors.primary, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GuideStep.entries.forEach {
                val tint by animateColorAsState(colors.primary.copy(alpha = if (it <= current) 1f else .16f))
                Box(Modifier.weight(1f).height(5.dp).background(tint, RoundedCornerShape(4.dp)))
            }
        }
        AnimatedContent(current.ordinal,
            transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                ((slideInHorizontally(tween(290)) { direction * it / 5 } + fadeIn(tween(240))) togetherWith
                    (slideOutHorizontally(tween(230)) { -direction * it / 6 } + fadeOut(tween(155)))).using(null)
            }, modifier = Modifier.weight(1f), label = "引导切换") { index ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val step = GuideStep.entries[index]
                Text(step.title, modifier = Modifier.semantics { heading() }, fontSize = 28.sp,
                    fontWeight = FontWeight.Bold, color = colors.onBackground)
                Text(step.summary, color = colors.onSurfaceVariantSummary, lineHeight = 23.sp)
                when (step) {
                    GuideStep.START -> {
                        GuideItem("01    登录数字杭电", "保存学号和密码后自动登录，已有登录有效时直接进入签到页。")
                        GuideItem("02    输入四位码", "等首页显示签到就绪，输入第 4 位后会自动提交，无需再点确认。")
                        GuideItem("03    核对结果", "看到签到完成后可在记录中回看。未收到确认时，先点「查看网页」核对考勤。")
                    }
                    GuideStep.ACCESS -> {
                        GuideItem("精确定位", "请允许精确位置，只有大致位置时无法继续。", requestLocation, location)
                        if (!location) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                            GuideAction("前往系统权限设置", false) {
                                context.startActivity(android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.parse("package:${context.packageName}")))
                            }
                        }
                        GuideItem("麦克风", "手动输入无需录音。语音功能需另配 MiMo API Key，监听时音频片段会上传至识别服务。", requestMic, microphone)
                    }
                    GuideStep.TOOLS -> {
                        GuideItem("顶部 · 当前状态", "先看是否显示「签到就绪」。定位中请稍候，遇到验证码点「查看网页」。右上角「设置」可管理账号。")
                        HomeSample()
                        GuideItem("多账号", "默认只选主账号。勾选要登录的账号，分别完成身份验证，全部就绪后输入一次四位码。仅限本人到课使用。")
                        GuideItem("键盘 · 输入与确认", "「退格」删除最后一位，「清除」重新输入。输入第 4 位后自动提交。确认弹窗下方保留键盘，等待时按键暂时锁定。")
                        GuideItem("下方 · 网页与记录", "「查看网页」打开学校原页面，「返回签到页」回到键盘。「查看记录」可回看本机结果并导出报告。超时请先核对学校考勤。")
                        GuideItem("声波与课表", "声波跳动时正在录音，点一下暂停，再点恢复。展开识别信息可看转写。在「设置 → 课表」导入 ICS 文件，首页会显示当前课和下一节课。")
                    }
                    GuideStep.MIMO -> {
                        if (saveMiMo == null) {
                            GuideItem("配置步骤", "在 mimo.mi.com 控制台创建 API Key。到「设置 → 签到 → MIMO 高级配置」填写密钥，使用默认识别模型 mimo-v2.5-asr。")
                            GuideItem("开启语音", "授予麦克风权限并开启自动语音监听。音频会发送到配置的服务，可能产生费用。请先征得录音许可。")
                        } else {
                            MiMoSetup(microphone, requestMic, saveMiMo, savingKey,
                                { savingKey = it }, { move(GuideStep.ACCOUNT) })
                        }
                    }
                    GuideStep.ACCOUNT -> {
                        if (setup != null) AccountSetup(setup, done)
                        else GuideItem("保存账号", "在设置的账号页保存学号和密码，已有登录有效时可直接进入签到页。")
                    }
                }
                if (step != GuideStep.ACCOUNT && !savingKey) {
                    val next = GuideStep.entries[step.ordinal + 1]
                    GuideAction(if (step == GuideStep.MIMO) "跳过配置" else next.title,
                        step != GuideStep.MIMO, enabled = step != GuideStep.ACCESS || location) { move(next) }
                    if (step == GuideStep.TOOLS) GuideAction("跳过配置", false) { move(GuideStep.ACCOUNT) }
                } else if (step == GuideStep.ACCOUNT && setup == null) {
                    GuideAction("返回设置", true) { done() }
                }
                if (!savingKey && step != GuideStep.START) GuideAction("上一步", false) {
                    if (current == step) move(previous())
                }
            }
        }
    }
}

@Composable
private fun HomeSample() {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(20.dp)).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("签到就绪", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = colors.onSurfaceContainer)
        Text("示例课程  ·  08:05  ·  定位已就绪", fontSize = 13.sp, color = colors.onSurfaceVariantSummary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            "0826".forEach { digit ->
                Text(digit.toString(), Modifier.weight(1f).background(colors.primary.copy(alpha = .1f),
                    RoundedCornerShape(12.dp)).padding(vertical = 9.dp),
                    color = colors.primary, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold, fontSize = 24.sp)
            }
        }
        Text("示例  ·  四位输满自动提交", color = colors.onSurfaceVariantSummary, fontSize = 13.sp)
    }
}

@Composable
private fun MiMoSetup(
    microphone: Boolean, requestMic: (() -> Unit)?, save: suspend (String, Boolean) -> Boolean,
    saving: Boolean, setSaving: (Boolean) -> Unit, next: () -> Unit
) {
    val colors = MiuixTheme.colorScheme
    val links = LocalUriHandler.current
    var key by remember { mutableStateOf("") }
    var listen by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    GuideItem("获取 API Key", "登录小米 MiMo 控制台，创建并复制 API Key。请勿使用数字杭电密码。")
    GuideAction("打开 MiMo 官网", false) {
        runCatching { links.openUri("https://mimo.mi.com/") }.onFailure { error = "请在浏览器中打开 mimo.mi.com" }
    }
    Text("API Key", color = colors.onBackground, fontWeight = FontWeight.Bold)
    BasicTextField(key, onValueChange = { key = it; error = "" }, enabled = !saving,
        modifier = Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(16.dp),
        singleLine = true, textStyle = TextStyle(color = colors.onSurfaceContainer, fontSize = 16.sp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(), cursorBrush = SolidColor(colors.primary),
        decorationBox = { input ->
            Box {
                if (key.isEmpty()) Text("粘贴密钥，保存在本机", color = colors.onSurfaceVariantSummary)
                input()
            }
        })
    Text("使用官方接口 api.xiaomimimo.com/v1 和模型 mimo-v2.5-asr。可在设置中修改。",
        color = colors.onSurfaceVariantSummary, fontSize = 14.sp, lineHeight = 21.sp)
    GuideItem("录音与费用", "请先征得录音许可。开启监听后，签到页就绪时会录音并上传音频片段，可能产生费用。", requestMic, microphone)
    Row(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(16.dp))
        .toggleable(value = listen, enabled = !saving, role = Role.Checkbox, onValueChange = { listen = it })
        .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("自动语音监听", Modifier.weight(1f), color = colors.onSurfaceContainer)
        Text(if (listen) "已开启" else "已关闭", color = if (listen) colors.primary else colors.onSurfaceVariantSummary)
    }
    if (listen && !microphone) Text("尚未授权麦克风，授权后才能开始监听。", color = colors.onSurfaceVariantSummary)
    if (error.isNotEmpty()) Text(error, color = colors.error)
    GuideAction(if (saving) "正在保存…" else "加密保存并继续", true) {
        if (key.isBlank() || key.trim().any { it.isWhitespace() }) error = "请填写完整的 API Key，或跳过此步骤。"
        else setSaving(true)
    }
    if (saving) LaunchedEffect(Unit) {
        val ok = save(key.trim(), listen)
        setSaving(false)
        if (ok) {
            key = ""
            next()
        } else error = "密钥未能保存，请重试或稍后在设置中配置。"
    }
}

@Composable
internal fun AccountSetup(save: suspend (String, String, String) -> Boolean, done: () -> Unit,
    multi: Boolean = false, initialName: String = "", initialUser: String = "", initialPassword: String? = "") {
    val colors = MiuixTheme.colorScheme
    var name by remember { mutableStateOf(initialName) }
    var user by remember { mutableStateOf(initialUser) }
    var password by remember(initialPassword) { mutableStateOf(initialPassword.orEmpty()) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    @Composable fun field(title: String, value: String, secret: Boolean, change: (String) -> Unit) {
        Text(title, color = colors.onBackground, fontWeight = FontWeight.Bold)
        BasicTextField(value, onValueChange = { error = ""; change(it) }, enabled = !saving && initialPassword != null,
            modifier = Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(18.dp))
                .padding(17.dp), singleLine = true,
            textStyle = TextStyle(color = colors.onSurfaceContainer, fontSize = 17.sp),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
    }
    field("姓名（选填）", name, false) { name = it.take(30) }
    field("学号", user, false) { next ->
        password = passwordAfterUserEdit(user, next, password)
        user = next
    }
    field("数字杭电密码", password, true) { password = it }
    if (error.isNotEmpty()) Text(error, color = colors.error)
    GuideAction(if (saving) "正在保存…" else if (multi) "保存账号" else "保存并登录", true, enabled = initialPassword != null && !saving) {
        if (user.isBlank() || password.isEmpty()) error = "请填写学号和密码"
        else if (!saving) saving = true
    }
    BackHandler(saving) { }
    if (saving) {
        LaunchedEffect(Unit) {
            if (save(user.trim(), password, name.trim())) done()
            else {
                error = if (multi) "请检查学号是否重复，或稍后重试。" else "未能保存账号，请重试。"
                saving = false
            }
        }
    }
}

@Composable
private fun GuideItem(title: String, body: String, request: (() -> Unit)? = null, granted: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(20.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = colors.onSurfaceContainer)
        Text(body, lineHeight = 22.sp, color = colors.onSurfaceVariantSummary)
        if (request != null) {
            if (granted) Text("已授权", color = colors.primary)
            else GuideAction("允许使用$title", false) { request() }
        }
    }
}

@Composable
internal fun GuideAction(title: String, primary: Boolean, enabled: Boolean = true, action: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Text(title, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
        .background(if (!enabled) colors.onBackground.copy(alpha = .08f) else if (primary) colors.primary else colors.primary.copy(alpha = .1f))
        .clickable(enabled = enabled, role = Role.Button, onClick = action).padding(15.dp),
        textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
        color = if (!enabled) colors.onSurfaceVariantSummary else if (primary) colors.onPrimary else colors.onBackground)
}

private var inputInitialized = false

// Initialize text input after the first frame without placing a focusable field on screen.
@Composable
internal fun WarmAccountInput() {
    var warm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!inputInitialized) {
            kotlinx.coroutines.delay(480)
            warm = true
            kotlinx.coroutines.delay(160)
            inputInitialized = true
            warm = false
        }
    }
    if (warm) androidx.compose.ui.layout.Layout(content = {
        Column { AccountSetup(save = { _, _, _ -> false }, done = {}, multi = true) }
    }) { children, bounds ->
        children.single().measure(androidx.compose.ui.unit.Constraints(maxWidth = bounds.maxWidth))
        layout(bounds.minWidth, bounds.minHeight) {}
    }
}
