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
    onStep: (GuideStep) -> Unit = {}, setup: (() -> Unit)? = null,
    done: () -> Unit
) {
    var step by remember { mutableStateOf(initial) }
    val colors = MiuixTheme.colorScheme
    fun move(target: GuideStep) {
        onStep(target)
        step = target
    }
    BackHandler(step != GuideStep.START) { move(GuideStep.entries[step.ordinal - 1]) }
    key(step) {
        Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("使用引导    ${step.ordinal + 1} / ${GuideStep.entries.size}", color = colors.primary,
                fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GuideStep.entries.forEach {
                    Box(Modifier.weight(1f).height(5.dp).background(
                        colors.primary.copy(alpha = if (it <= step) 1f else .16f), RoundedCornerShape(4.dp)))
                }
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
                GuideStep.ACCOUNT -> {
                    GuideItem("保存账号", "学号和密码加密保存在本机。开启自动登录后，会在学校认证页自动填表并尝试登录。")
                    GuideItem("网页登录", "无需在应用设置中保存密码。学校的登录状态过期后，需再次登录。")
                }
            }
            if (step != GuideStep.ACCOUNT) {
                GuideAction(if (step == GuideStep.START) "开始设置" else "继续选择登录方式", true) {
                    move(GuideStep.entries[step.ordinal + 1])
                }
            } else if (setup != null) {
                GuideAction("设置自动登录", true, setup)
                GuideAction("直接网页登录", false, done)
            } else GuideAction("返回设置", true, done)
            if (step != GuideStep.START) GuideAction("上一步", false) {
                move(GuideStep.entries[step.ordinal - 1])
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
