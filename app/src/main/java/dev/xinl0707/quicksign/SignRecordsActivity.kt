package dev.xinl0707.quicksign

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class SignRecordsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            QuickSignTheme {
                RecordsScreen { id ->
                    startActivity(Intent(this, SignRecordDetailActivity::class.java)
                        .putExtra("record_id", id))
                }
            }
        }
    }

    @Composable
    private fun RecordsScreen(open: (Long) -> Unit) {
        var records by remember { mutableStateOf<List<RecordGroup>?>(null) }
        var deleting by remember { mutableStateOf<Long?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var refresh by remember { mutableIntStateOf(0) }

        LaunchedEffect(refresh) {
            val id = deleting
            error = null
            try {
                records = RecordRepository(applicationContext).listAfterDeleting(id)
            } catch (e: android.database.SQLException) {
                error = if (id == null) "读取失败" else "删除或刷新失败，请刷新核对"
            } finally {
                deleting = null
            }
        }

        val colors = MiuixTheme.colorScheme
        Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()
            .padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("签到记录", color = colors.onBackground, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(records?.let { "共 ${it.size} 次" }.orEmpty(), Modifier.weight(1f).padding(start = 10.dp),
                    color = colors.onSurfaceVariantSummary, fontSize = 14.sp)
                Text("返回", Modifier.clip(RoundedCornerShape(16.dp)).background(colors.primary.copy(alpha = .09f))
                    .clickable { finish() }.padding(horizontal = 18.dp, vertical = 12.dp), color = colors.primary)
            }
            val list = records
            val message = error
            when {
                message != null -> TextButton(text = "$message · 刷新", onClick = { refresh++ })
                list == null -> Text("正在加载…", color = colors.onBackground)
                list.isEmpty() -> Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(24.dp)) {
                    Text("暂无签到记录", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("签到后可在这里查看结果和导出报告。", Modifier.padding(top = 8.dp), color = colors.onSurfaceVariantSummary)
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 20.dp)) {
                    list.groupBy { day.format(Instant.ofEpochMilli(it.time)) }.forEach { (date, groups) ->
                        item(key = date) {
                            Text(date, Modifier.padding(start = 4.dp, top = 8.dp, bottom = 3.dp),
                                fontSize = 14.sp, fontWeight = FontWeight.Bold, color = colors.onSurfaceVariantSummary)
                        }
                        items(groups, key = { it.id }) { group ->
                            Box(Modifier.animateItem()) {
                                RecordCard(group, open) { row ->
                                    if (deleting == null) sheet("删除这条签到记录？",
                                        "${group.course} · ${row.source}\n删除后无法恢复，其他账号的记录会保留。",
                                        primary = "删除记录", destructive = true) {
                                        deleting = row.id
                                        refresh++
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    }
}

private fun formatter(pattern: String) =
    DateTimeFormatter.ofPattern(pattern, Locale.CHINA).withZone(ZoneId.systemDefault())

private val day = formatter("yyyy 年 M 月 d 日   EEEE")
private val clock = formatter("HH:mm")
private val RecordSummary.source get() = when {
    account.isNotEmpty() -> account.removePrefix("多账号 · ")
    method == SignRecord.METHOD_VOICE -> "语音签到"
    else -> "键盘签到"
}
private val RecordSummary.result get() = when (status) {
    SignRecord.STATUS_SUCCESS -> "已成功"
    SignRecord.STATUS_REJECTED -> "签到失败"
    SignRecord.STATUS_INVALID -> "待核对"
    else -> "输入失败"
}

@Composable
private fun RecordCard(group: RecordGroup, open: (Long) -> Unit, delete: (RecordSummary) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val rows = group.rows
    val first = rows.first()
    var expanded by rememberSaveable(group.id) { mutableStateOf(false) }
    val angle by animateFloatAsState(if (expanded) 90f else 0f, label = "展开记录")
    val summary = when {
        rows.size == 1 -> first.result
        group.successes == rows.size -> "全部成功"
        group.unknown > 0 -> "${group.unknown} 人待核对"
        group.successes == 0 -> "全部失败"
        else -> "${group.successes}/${rows.size} 成功"
    }
    val tint = when {
        group.successes == rows.size -> colors.primary
        group.unknown > 0 -> colors.onSurfaceVariantSummary
        else -> colors.error
    }
    val source = if (rows.size == 1) first.source else "${rows.size} 人签到"
    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }
            .padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(group.course, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurfaceContainer,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${clock.format(Instant.ofEpochMilli(group.time))}  ·  $source", fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(first.code.ifEmpty { "—" }, fontSize = 19.sp, letterSpacing = 1.sp,
                    fontWeight = FontWeight.Bold, color = colors.onSurfaceContainer)
                Text(summary, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
            Text("›", Modifier.padding(start = 10.dp).rotate(angle), fontSize = 22.sp, color = colors.onSurfaceVariantSummary)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                if (first.courseStart > 0 && first.courseEnd > 0) {
                    Text("上课时间  ${clock.format(Instant.ofEpochMilli(first.courseStart))} – ${clock.format(Instant.ofEpochMilli(first.courseEnd))}",
                        Modifier.padding(bottom = 10.dp), fontSize = 13.sp, color = colors.onSurfaceVariantSummary)
                }
                rows.sortedByDescending { it.source.startsWith("主") }.forEach { row ->
                    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.onSurfaceVariantSummary.copy(alpha = .12f)))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable { open(row.id) }.padding(vertical = 11.dp)) {
                            Text(row.source, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.onSurfaceContainer)
                            Text("${row.result}   ·   查看详情 ›", fontSize = 13.sp, color = colors.primary)
                        }
                        Text("删除", Modifier.clickable { delete(row) }.padding(horizontal = 9.dp, vertical = 15.dp),
                            color = colors.error, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}
