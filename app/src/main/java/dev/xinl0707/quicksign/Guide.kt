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
    ACCESS("按需开启权限", "两项权限都可以稍后再开。拒绝授权不会阻止登录。"),
    TOOLS("熟悉你的首页", "课表和语音都可以以后再配，不影响手动输入。"),
    ACCOUNT("选择登录方式", "登录由数字杭电完成。遇到验证码时，请在学校网页上手动验证。");

    companion object {
        fun restore(value: String?) = if (value == null) null else entries.find { it.name == value } ?: START
    }
}

@Composable
internal fun Guide(
    initial: GuideStep = GuideStep.START,
    location: Boolean = false, microphone: Boolean = false,
    requestLocation: (() -> Unit)? = null, requestMic: (() -> Unit)? = null,
    onStep: (GuideStep) -> Unit = {}, setup: (suspend (String, String) -> Boolean)? = null,
    done: () -> Unit
) {
    var current by remember { mutableStateOf(initial) }
    var editing by remember { mutableStateOf(false) }
    val colors = MiuixTheme.colorScheme
    fun move(target: GuideStep) {
        onStep(target)
        current = target
    }
    BackHandler(editing || current != GuideStep.START) {
        if (editing) editing = false else GuideStep.entries.getOrNull(current.ordinal - 1)?.let(::move)
    }
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding().imePadding()
        .padding(horizontal = 22.dp)) {
        Text(if (editing) "账号设置" else "使用引导    ${current.ordinal + 1} / ${GuideStep.entries.size}",
            modifier = Modifier.padding(vertical = 16.dp), color = colors.primary, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GuideStep.entries.forEach {
                val tint by animateColorAsState(colors.primary.copy(alpha = if (it <= current) 1f else .16f))
                Box(Modifier.weight(1f).height(5.dp).background(tint, RoundedCornerShape(4.dp)))
            }
        }
        AnimatedContent(if (editing) GuideStep.entries.size else current.ordinal,
            transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                (slideInHorizontally(tween(290)) { direction * it / 5 } + fadeIn(tween(240))) togetherWith
                    (slideOutHorizontally(tween(230)) { -direction * it / 6 } + fadeOut(tween(155)))
            }, modifier = Modifier.weight(1f), label = "引导切换") { index ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val step = GuideStep.entries.getOrNull(index)
                if (step == null) {
                    if (setup != null) AccountSetup(setup, { editing = false }, done)
                    return@Column
                }
                Text(step.title, modifier = Modifier.semantics { heading() }, fontSize = 28.sp,
                    fontWeight = FontWeight.Bold, color = colors.onBackground)
                Text(step.summary, color = colors.onSurfaceVariantSummary, lineHeight = 23.sp)
                when (step) {
                    GuideStep.START -> {
                        GuideItem("01    登录数字杭电", "可以保存账号自动登录，也可以只在学校网页上登录。")
                        GuideItem("02    输入四位码", "等首页显示签到就绪，输入第 4 位后会自动提交，无需再点确认。")
                        GuideItem("03    核对结果", "看到签到完成后可在记录中回看。未收到确认时，先点「查看网页」核对考勤。")
                    }
                    GuideStep.ACCESS -> {
                        GuideItem("精确定位", "学校可能需要定位来核验到课位置。", requestLocation, location)
                        GuideItem("麦克风", "手动输入无需录音。语音功能需另配 MiMo API Key，监听时音频片段会上传至识别服务。", requestMic, microphone)
                    }
                    GuideStep.TOOLS -> {
                        GuideItem("课表提醒", "在「设置 → 课表」导入 ICS 文件，首页就能显示当前课程和下一节课。")
                        GuideItem("语音输入", "在「设置 → 签到」配置识别服务。请先征得录音许可。点击首页声波可暂停或恢复监听。")
                        GuideItem("遇到登录问题", "先点「查看网页」检查是否需要验证。仍无法登录时，在「设置 → 账号」重新登录。可从「更多」导出登录诊断。")
                    }
                    GuideStep.ACCOUNT -> {
                        GuideItem("保存账号", "学号和密码加密保存在本机。开启自动登录后，会在学校认证页自动填表并尝试登录。")
                        GuideItem("网页登录", "无需在应用设置中保存密码。学校的登录状态过期后，需再次登录。")
                    }
                }
                if (step != GuideStep.ACCOUNT) {
                    GuideAction(listOf("了解权限", "了解首页功能", "选择登录方式")[step.ordinal], true) {
                        move(GuideStep.entries[step.ordinal + 1])
                    }
                } else if (setup != null) {
                    GuideAction("设置自动登录", true) { editing = true }
                    GuideAction("直接网页登录", false, done)
                } else GuideAction("返回设置", true, done)
                if (step != GuideStep.START) GuideAction("上一步", false) {
                    move(GuideStep.entries[step.ordinal - 1])
                }
            }
        }
    }
}

@Composable
private fun AccountSetup(save: suspend (String, String) -> Boolean, back: () -> Unit, done: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    Text("登录数字杭电", fontSize = 27.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
    Text("仅在点保存后，应用才会加密保存学号和密码，并开启自动登录。可随时在「设置 → 账号」关闭。",
        color = colors.onSurfaceVariantSummary, lineHeight = 22.sp)
    @Composable fun field(title: String, value: String, secret: Boolean, change: (String) -> Unit) {
        Text(title, color = colors.onBackground, fontWeight = FontWeight.Bold)
        BasicTextField(value, onValueChange = { error = ""; change(it) },
            modifier = Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(18.dp))
                .padding(17.dp), singleLine = true,
            textStyle = TextStyle(color = colors.onSurfaceContainer, fontSize = 17.sp),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
    }
    field("学号", user, false) { user = it }
    field("数字杭电密码", password, true) { password = it }
    if (error.isNotEmpty()) Text(error, color = colors.error)
    GuideAction(if (saving) "正在保存…" else "保存并登录", true) {
        if (user.isBlank() || password.isEmpty()) error = "请填写学号和密码"
        else if (!saving) saving = true
    }
    BackHandler(saving) { }
    if (saving) {
        LaunchedEffect(Unit) {
            if (save(user.trim(), password)) done()
            else {
                error = "未能保存账号，请重试或返回选择网页登录。"
                saving = false
            }
        }
    } else GuideAction("返回选择登录方式", false, back)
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
            else GuideAction("允许使用$title", false, request)
        }
    }
}

@Composable
private fun GuideAction(title: String, primary: Boolean, action: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Text(title, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
        .background(if (primary) colors.primary else colors.primary.copy(alpha = .1f))
        .clickable(role = Role.Button, onClick = action).padding(15.dp),
        textAlign = TextAlign.Center, fontWeight = FontWeight.Bold,
        color = if (primary) colors.onPrimary else colors.onBackground)
}
