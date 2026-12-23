package dev.xinl0707.quicksign

import android.app.Activity
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.*
import android.graphics.drawable.GradientDrawable

private fun Activity.padPx(v: Int) = (resources.displayMetrics.density * v).toInt()
private fun Activity.padShape(color: Int, radius: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = padPx(radius).toFloat()
}

internal fun Activity.button(label: String, bg: Int, fg: Int, big: Boolean = false, radius: Int = 14): Button {
    val palette = ThemePalette.palette(themeStyle(), systemNightMode())
    val b = Button(this)
    b.text = label
    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (big) 16f else 13f)
    b.background = padShape(bg, radius)
    b.setTextColor(if (bg == palette.accent) palette.onAccent else fg)
    b.isAllCaps = false
    b.gravity = Gravity.CENTER
    b.minHeight = padPx(if (big) 48 else 42)
    b.setPadding(padPx(10), 0, padPx(10), 0)
    // 统一按压反馈：按下轻微缩小、松开回弹（不消费事件，不影响点击）
    b.setOnTouchListener { v, ev ->
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN ->
                v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start()
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
        }
        false
    }
    return b
}

internal class SignPad(private val host: Activity, onKey: (String) -> Unit) {
    val display: LinearLayout
    val grid: GridLayout
    private val codeDigitViews = mutableListOf<TextView>()
    private fun dp(n: Int) = host.padPx(n)

    init {
        val palette = ThemePalette.palette(host.themeStyle(), host.systemNightMode())
        val compact = host.resources.configuration.screenHeightDp < 720
        val slotSize = dp(if (compact) 46 else 58)
        display = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (i in 0 until 4) {
            val slot = FrameLayout(host).apply { background = host.padShape(palette.light, 16) }
            val digit = TextView(host).apply {
                textSize = if (compact) 32f else 42f
                setTextColor(palette.accent)
                gravity = Gravity.CENTER
                includeFontPadding = false   // 去掉字体上下内边距，数字与槽更贴近、视觉更居中
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                visibility = View.INVISIBLE
            }
            slot.addView(digit, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            codeDigitViews.add(digit)
            display.addView(slot, LinearLayout.LayoutParams(slotSize, slotSize).apply {
                marginStart = dp(4)
                marginEnd = dp(4)
            })
        }
        grid = GridLayout(host).apply {
            columnCount = 3
            rowCount = 4
            val inset = dp(if (compact) 2 else 6)
            setPadding(dp(16), inset, dp(16), inset)
        }
        // 数字键盘：清除 + 0 + 退格（0 居中，退格/清除对调：清除在左、退格在右），输满 4 位再注入
        val panelDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "clear", "0", "del")
        for (d in panelDigits) {
            val isDigit = d.length == 1 && d[0].isDigit()
            val b = host.button(
                when (d) {
                    "del" -> "退格"
                    "clear" -> "清除"
                    else -> d
                },
                if (d == "del" || d == "clear") palette.light else palette.keyBg,
                if (isDigit) palette.keyText else palette.text, big = true, radius = 22
            )
            // 数字键大号加粗，退格/清除克制：签到台的主操作是数字
            b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (isDigit) 28f else 16f)
            b.setTypeface(if (isDigit) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT)
            b.setOnClickListener {
                onKey(d)
            }
            val lp = GridLayout.LayoutParams()
            lp.width = 0
            lp.height = dp(if (compact) 48 else 60)
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1, 1f)
            val gap = dp(if (compact) 2 else 4)
            lp.setMargins(dp(5), gap, dp(5), gap)
            grid.addView(b, lp)
        }
    }

    fun render(manualCode: String) {
        for (i in 0 until 4) {
            val ch = if (i < manualCode.length) manualCode[i].toString() else ""
            val d = codeDigitViews[i]
            if (ch.isEmpty()) {
                if (d.visibility != View.VISIBLE || d.tag == "leaving") continue
                d.tag = "leaving"
                d.animate().cancel()
                d.animate().alpha(0f).translationY(-dp(6).toFloat()).scaleX(.84f).scaleY(.84f)
                    .setDuration(110).withEndAction {
                        if (d.tag == "leaving") {
                            d.visibility = View.INVISIBLE
                            d.tag = null
                        }
                    }.start()
            } else if (d.tag == "leaving" || d.visibility != View.VISIBLE || d.text.toString() != ch) {
                d.tag = null
                d.animate().cancel()
                d.text = ch
                d.visibility = View.VISIBLE
                d.alpha = 0f
                d.translationY = dp(9).toFloat()
                d.scaleX = .78f
                d.scaleY = .78f
                d.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(155).setInterpolator(easeOut).start()
            }
        }
    }

}

/** Both sign-in flows use the same code size, spinner and status line. */
internal class SubmissionCard(host: Activity) : LinearLayout(host) {
    val digits: TextView
    val hint: TextView

    init {
        fun dp(value: Int) = host.padPx(value)
        val palette = ThemePalette.palette(host.themeStyle(), host.systemNightMode())
        orientation = VERTICAL
        gravity = Gravity.CENTER
        background = host.padShape(palette.card, 30)
        setPadding(dp(24), dp(28), dp(24), dp(26))
        digits = TextView(host).apply {
            text = "0000"
            textSize = 68f
            setAutoSizeTextTypeUniformWithConfiguration(26, 68, 2, TypedValue.COMPLEX_UNIT_SP)
            maxLines = 1
            setTextColor(palette.accent)
            gravity = Gravity.CENTER
            letterSpacing = .09f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }
        addView(digits, LinearLayout.LayoutParams(-1, dp(92)))
        val submitPulse = ProgressBar(host, null, android.R.attr.progressBarStyleSmall).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.accent)
        }
        addView(submitPulse, LinearLayout.LayoutParams(dp(24), dp(24)))
        hint = TextView(host).apply {
            text = "正在填写签到码"
            textSize = 16f
            setTextColor(palette.text)
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(12), 0, 0)
        }
        addView(hint, LinearLayout.LayoutParams(-1, -2))
    }
}
