package dev.xinl0707.quicksign

object Disclaimer {
    const val intro = "上课啦是个人开发的签到辅助工具，与杭州电子科技大学无官方关联。"
    val sections = listOf(
        "使用规则" to "仅限本人到课后使用。请遵守学校规定，不得代签或伪造考勤。",
        "签到结果" to "自动登录和签到可能因网络、网页变更或识别错误而失败。验证码需本人完成，考勤以学校记录为准。",
        "账号与数据" to "选择保存账号后，学号和密码会加密保存在本机，用于登录学校系统。也可直接网页登录。签到记录可能包含签到码和语音转写，分享日志前请检查内容。",
        "定位与录音" to "学校可能需要定位来核验到课情况。开启语音监听后，音频片段会发送至配置的识别服务，可能产生费用。请先取得录音许可。手动输入无需麦克风。",
    )
    val TEXT_TEMPLATE by lazy {
        intro + "\n\n" + sections.joinToString("\n\n") { (title, body) -> "**$title**\n$body" } +
            "\n\n适用版本  v__VER__"
    }
}
