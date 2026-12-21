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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        var records by remember { mutableStateOf<List<RecordSummary>?>(null) }
        var pending by remember { mutableStateOf<RecordSummary?>(null) }
        var deleting by remember { mutableStateOf<Long?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        var refresh by remember { mutableIntStateOf(0) }

        LaunchedEffect(refresh) {
            val id = deleting
            error = null
            try {
                records = withContext(Dispatchers.IO) {
                    SignRecordStore(applicationContext).use { store ->
                        if (id != null) store.deleteRecord(id)
                        store.summaries()
                    }
                }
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
                TextButton(text = "返回", onClick = { finish() })
                Text("签到记录", Modifier.weight(1f).padding(start = 12.dp),
                    color = colors.onBackground, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                records?.let { Text("共 ${it.size} 条", color = colors.onSurfaceVariantSummary) }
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
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 20.dp)) {
                    items(list, key = { it.id }) { record ->
                        RecordCard(record, { open(record.id) }) {
                            if (deleting == null) pending = record
                        }
                    }
                }
            }
        }
        pending?.let { record ->
            Dialog(onDismissRequest = { pending = null }) {
                Card(insideMargin = PaddingValues(20.dp)) {
                    Text("删除这条签到记录？", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("${record.title} · ${record.code.ifEmpty { "—" }}\n${resultTime.format(Instant.ofEpochMilli(record.tsResult))}\n删除后不可恢复。",
                        Modifier.padding(vertical = 16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(text = "取消", onClick = { pending = null })
                        TextButton(text = "删除", onClick = {
                            pending = null
                            deleting = record.id
                            refresh++
                        })
                    }
                }
            }
        }
    }
}

private fun formatter(pattern: String) =
    DateTimeFormatter.ofPattern(pattern, Locale.CHINA).withZone(ZoneId.systemDefault())

private val startTime = formatter("MM月dd日 HH:mm")
private val endTime = formatter("HH:mm")
private val resultTime = formatter("MM月dd日 HH:mm:ss")
private val RecordSummary.title get() = courseName.ifEmpty { "课程名未知" }

@Composable
private fun RecordCard(record: RecordSummary, open: () -> Unit, delete: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val success = record.status == SignRecord.STATUS_SUCCESS
    val status = when (record.status) {
        SignRecord.STATUS_SUCCESS -> "签到成功"
        SignRecord.STATUS_INVALID -> "未收到确认"
        else -> "输入失败"
    }
    val method = if (record.method == SignRecord.METHOD_VOICE) "语音签到" else "键盘签到"
    val courseTime = if (record.courseStart > 0 && record.courseEnd > 0)
        "${startTime.format(Instant.ofEpochMilli(record.courseStart))} - ${endTime.format(Instant.ofEpochMilli(record.courseEnd))}"
    else "未知"
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp),
        onClick = open, showIndication = true) {
        Text(record.title, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text("$status · $method", Modifier.padding(vertical = 6.dp),
            color = if (success) colors.primary else colors.error)
        Text("课程时间：$courseTime", color = colors.onSurfaceVariantSummary)
        Text("签到时间：${resultTime.format(Instant.ofEpochMilli(record.tsResult))}",
            color = colors.onSurfaceVariantSummary)
        if (success && record.statsText.isNotBlank()) Text(record.statsText)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(record.code.ifEmpty { "—" }, Modifier.weight(1f), color = colors.primary,
                fontSize = 24.sp, fontWeight = FontWeight.Bold)
            TextButton(text = "删除", onClick = delete)
        }
    }
}
