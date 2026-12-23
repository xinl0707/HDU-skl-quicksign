package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class LogReportTest {
    @Before fun clear() = DebugLog.clear()

    @Test fun olderSignDoesNotIncludeTodaysLog() {
        DebugLog.info("登录", "当前会话")
        val old = SignRecord(tsResult = 100, tsSubmit = 99, status = SignRecord.STATUS_INVALID)
        val events = DebugLog.forRecord(old)
        assertEquals(1, events.size)
        assertTrue(events.single().message.contains("未收到签到确认"))
        assertFalse(events.single().message.contains("当前会话"))
    }

    @Test fun signUsesSubmissionTimeAndResultCutoff() {
        val start = DebugLog.sessionStarts().last()
        DebugLog.info("登录", "验证成功")
        val end = DebugLog.snapshot().last().time
        val events = DebugLog.forRecord(SignRecord(tsResult = end, tsSubmit = start))
        assertEquals("验证成功", events.first().message)
        assertEquals("签到摘要", events.last().tag)
        assertTrue(DebugLog.snapshot(end + 1).isEmpty())
    }

    @Test fun longLogBoundedAndPreviewIndependent() {
        repeat(1100) { DebugLog.info("设置", "测试".repeat(210)) }
        assertEquals(1000, DebugLog.snapshot().size)
        assertEquals(150, DebugLog.dump().lines().size)
        val report = LogReport("全部", DebugLog.snapshot())
        DebugLog.clear()
        assertTrue(DebugLog.snapshot().isEmpty())
        assertTrue(report.render(false, "3.2.12", 37).toByteArray().size > 1000000)
    }

    @Test fun csvEscapesFormulasQuotesAndHasBom() {
        DebugLog.info("登录", "=SUM(1,2)\"示例\"")
        val csv = LogReport("登录诊断", DebugLog.snapshot()).render(true, "3.2.12", 37)
        assertTrue(csv.startsWith("\uFEFF时间,级别"))
        assertTrue(csv.contains("\"'=SUM(1,2)\"\"示例\"\"\""))
        assertTrue(csv.endsWith("\r\n"))
    }

    @Test fun credentialsAreOmittedFromBothFormats() {
        listOf("Cookie: sensitive", "sessionId=sensitive", "密码 sensitive", "API Key sensitive",
            "https://example.org/?ticket=sensitive", "识别依据=sensitive", "提交 8197").forEach {
            DebugLog.info("系统", it)
        }
        for (csv in listOf(true, false)) {
            val export = LogReport("全部", DebugLog.snapshot()).render(csv, "3.2.12", 37)
            assertFalse(export.contains("sensitive"))
            assertFalse(export.contains("提交 8197"))
        }
    }

    @Test fun loginFilterAndSummaryCounts() {
        DebugLog.warn("登录", "等待重试")
        DebugLog.error("登录", "无法连接")
        DebugLog.info("设置", "打开设置")
        val text = LogReport("登录诊断", DebugLog.snapshot(loginOnly = true)).render(false, "3.2.12", 37)
        assertTrue(text.contains("共 2 条 · 警告 1 · 错误 1"))
        assertFalse(text.contains("打开设置"))
    }
}
