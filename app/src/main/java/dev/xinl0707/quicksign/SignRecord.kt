package dev.xinl0707.quicksign

/**
 * 签到记录实体（仅本机留存）。
 * 每次提交最多记录一次结果。
 *
 * status 取值：
 *  - STATUS_SUCCESS   0：学校页面确认签到完成
 *  - STATUS_INVALID   1：未收到确认或提交中断
 *  - STATUS_REJECTED 3：学校页面明确提示失败
 *  - STATUS_INJECT_FAIL 2：自动输入失败（JS 注入失败/轮询超时）
 *
 * method 取值：
 *  - "voice"  语音提取（MIMO 识别路径）
 *  - "manual" 手动键盘输入
 */
data class SignRecord(
    val id: Long = 0,
    val status: Int = STATUS_SUCCESS,
    val courseName: String = "",
    val courseStart: Long = 0,
    val courseEnd: Long = 0,
    val code: String = "",
    val method: String = METHOD_MANUAL,
    val tsSubmit: Long = 0,
    val tsResult: Long = 0,
    val statsText: String = "",
    val hoursText: String = "",
    val ratioText: String = "",
    val shotPath: String = "",
    val appVersion: String = "",
    val note: String = "",
    /** 语音签到时 MIMO 识别的转写依据（如「签到码是八五一七」）；手动输入为空 */
    val asrText: String = "",
    val batchId: String = ""
) {
    companion object {
        const val STATUS_SUCCESS = 0
        const val STATUS_INVALID = 1
        const val STATUS_REJECTED = 3
        const val STATUS_INJECT_FAIL = 2

        const val METHOD_VOICE = "voice"
        const val METHOD_MANUAL = "manual"

        const val STATUS_MAX = 1000   // 本地留存上限：超出清理最旧（连带截图）
    }
}


/** 列表只读取展示字段，不加载语音转写、截图路径或语音备注。 */
internal data class RecordSummary(
    val id: Long,
    val status: Int,
    val courseName: String,
    val courseStart: Long,
    val courseEnd: Long,
    val code: String,
    val method: String,
    val tsResult: Long,
    val statsText: String,
    val account: String = "",
    val tsSubmit: Long = tsResult,
    val batchId: String = ""
)
