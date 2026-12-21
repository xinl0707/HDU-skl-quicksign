package dev.xinl0707.quicksign

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Register before STARTED. Only a filename crosses activity recreation or the Binder boundary. */
internal class LogExport(private val activity: ComponentActivity) {
    private val folder get() = File(activity.cacheDir, "reports")
    private var pending: String? = null
    private var busy = false

    private fun notifyUser(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun picker(mime: String) = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument(mime)
    ) { uri ->
        val name = pending
        pending = null
        if (name == null) return@registerForActivityResult notifyUser("导出已中断，请重新选择日志")
        val file = File(folder, name)
        if (uri == null) {
            file.delete()
            return@registerForActivityResult notifyUser("已取消保存")
        }
        activity.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    file.inputStream().use { input ->
                        checkNotNull(activity.contentResolver.openOutputStream(uri, "wt")).use { out ->
                            check(input.copyTo(out) > 0)
                        }
                    }
                }.also { file.delete() }.isSuccess
            }
            notifyUser(if (ok) "已保存到所选位置 · $name" else "无法写入文件，请检查可用空间或更换保存位置")
        }
    }
    private val textPicker = picker("text/plain")
    private val csvPicker = picker("text/csv")

    fun restore(state: Bundle?) { pending = state?.getString("pendingReport") }
    fun save(state: Bundle) { state.putString("pendingReport", pending) }

    fun chooseScope() {
        val sessions = DebugLog.sessionStarts()
        val labels = listOf("登录诊断 · 全部可用", "全部运行日志") +
            sessions.reversed().mapIndexed { i, t ->
                (if (i == 0) "最近一次" else "启动记录") + " · " + DebugLog.time(t).take(19)
            }
        AlertDialog.Builder(activity).setTitle("选择日志范围")
            .setItems(labels.toTypedArray()) { _, i ->
                val events = if (i < 2) DebugLog.snapshot(loginOnly = i == 0) else {
                    val index = sessions.size - (i - 1)
                    val until = sessions.getOrNull(index + 1)?.minus(1) ?: Long.MAX_VALUE
                    DebugLog.snapshot(sessions[index], until)
                }
                show(LogReport(labels[i], events))
            }.setNegativeButton("取消", null).show()
    }

    fun record(rec: SignRecord) {
        val events = DebugLog.forRecord(rec)
        show(LogReport(if (events.size == 1) "签到摘要 · 原运行日志已不可用" else "签到过程与结果", events))
    }

    private fun show(report: LogReport) {
        if (report.events.isEmpty()) return notifyUser("所选范围没有日志，请先复现问题再导出")
        val formats = arrayOf("TXT · 适合阅读和反馈", "CSV · 适合表格筛选")
        var csv = false
        AlertDialog.Builder(activity)
            .setTitle("${report.scope}\n${report.events.size} 条 · 请选择格式")
            .setSingleChoiceItems(formats, 0) { _, i -> csv = i == 1 }
            .setNegativeButton("取消", null)
            .setNeutralButton("分享文件") { _, _ -> prepare(report, csv, true) }
            .setPositiveButton("另存为") { _, _ -> prepare(report, csv, false) }
            .show()
    }

    private fun prepare(report: LogReport, csv: Boolean, share: Boolean) {
        if (busy || pending != null) return notifyUser("正在处理上一次导出")
        busy = true
        activity.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val version = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "未知"
                    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"))
                    val ext = if (csv) "csv" else "txt"
                    folder.mkdirs()
                    folder.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000L }
                        ?.forEach { it.delete() }
                    File(folder, "QuickSign_${stamp}.$ext").apply {
                        writeText(report.render(csv, version, Build.VERSION.SDK_INT), Charsets.UTF_8)
                    }
                }
                if (share) {
                    val uri = FileProvider.getUriForFile(activity, activity.packageName + ".reports", file)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = if (csv) "text/csv" else "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri(file.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(send, "分享日志文件"))
                } else {
                    pending = file.name
                    (if (csv) csvPicker else textPicker).launch(file.name)
                }
            } catch (e: Exception) {
                pending = null
                notifyUser("导出未完成，请检查存储空间或尝试其他分享方式")
            } finally {
                busy = false
            }
        }
    }
}
