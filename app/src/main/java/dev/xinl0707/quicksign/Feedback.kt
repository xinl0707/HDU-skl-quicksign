package dev.xinl0707.quicksign

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.animation.PathInterpolator
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

internal val easeOut = PathInterpolator(.2f, 0f, 0f, 1f)
private fun Activity.px(n: Int) = (resources.displayMetrics.density * n).toInt()
private fun Activity.shape(tint: Int, radius: Int) = GradientDrawable().apply {
    setColor(tint)
    cornerRadius = px(radius).toFloat()
}

internal fun View.arrive(direction: Int = 0) {
    animate().cancel()
    alpha = 0f
    val distance = resources.displayMetrics.density * 18
    translationY = if (direction == 0) distance else 0f
    translationX = direction * distance
    animate().alpha(1f).translationY(0f).translationX(0f).setDuration(275).setInterpolator(easeOut).start()
}

internal fun View.reveal(show: Boolean) {
    if (show == (visibility == View.VISIBLE)) return
    visibility = if (show) View.VISIBLE else View.GONE
    if (show) arrive()
}

internal fun Activity.notice(message: String) {
    if (isFinishing || isDestroyed) return
    val host = findViewById<FrameLayout>(android.R.id.content) ?: return
    host.findViewWithTag<View>("quick_notice")?.let { host.removeView(it) }
    val p = ThemePalette.palette(themeStyle(), systemNightMode())
    val bar = TextView(this).apply {
        tag = "quick_notice"
        text = message
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(p.bg)
        background = shape(p.text, 22)
        elevation = px(6).toFloat()
        setPadding(px(20), px(13), px(20), px(13))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    host.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
        setMargins(px(18), 0, px(18), px(28) + (androidx.core.view.ViewCompat.getRootWindowInsets(host)?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.ime())?.bottom ?: 0))
    })
    bar.arrive()
    val accessibility = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    val delay = if (android.os.Build.VERSION.SDK_INT >= 29)
        accessibility.getRecommendedTimeoutMillis(3200, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT)
        else 3500
    bar.postDelayed({
        if (bar.parent === host) bar.animate().alpha(0f).translationY(px(10).toFloat()).setDuration(180)
            .withEndAction { host.removeView(bar) }.start()
    }, delay.toLong())
}

/** Shared surface for choices, explanations and confirmations. Long content scrolls independently. */
internal fun ComponentActivity.sheet(
    title: String, body: CharSequence = "", choices: List<Pair<String, () -> Unit>> = emptyList(),
    primary: String? = null, cancel: String? = "取消", destructive: Boolean = false,
    attention: Boolean = false, onCancel: () -> Unit = {}, action: () -> Unit = {}
): Dialog? {
    if (isDestroyed || isFinishing) return null
    val p = ThemePalette.palette(themeStyle(), systemNightMode())
    val dialog = Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = shape(p.card, 28)
        setPadding(px(20), px(20), px(20), px(18))
    }
    fun line(label: CharSequence, size: Float, tint: Int) = TextView(this).apply {
        text = label
        textSize = size
        setTextColor(tint)
        setLineSpacing(px(3).toFloat(), 1f)
    }
    if (attention) {
        val badge = line("!", 24f, p.danger).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setTypeface(Typeface.DEFAULT_BOLD)
            background = shape(androidx.core.graphics.ColorUtils.setAlphaComponent(p.danger, 32), 24)
            alpha = 0f
            scaleX = .72f
            scaleY = .72f
        }
        panel.addView(badge, LinearLayout.LayoutParams(px(46), px(46)).apply {
            leftMargin = px(4)
            bottomMargin = px(10)
        })
        badge.post {
            badge.animate().alpha(1f).scaleX(1f).scaleY(1f).setInterpolator(easeOut)
                .setStartDelay(80).setDuration(225).start()
        }
    }
    panel.addView(line(title, 21f, p.text).apply {
        setTypeface(Typeface.DEFAULT_BOLD)
        setPadding(px(4), px(3), px(4), px(14))
    })
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    if (body.isNotEmpty()) list.addView(line(body, 15f, p.sub).apply {
        setPadding(px(4), 0, px(4), px(12))
        setTextIsSelectable(true)
    })
    fun control(label: String, filled: Boolean, click: () -> Unit): TextView {
        val tint = if (destructive) p.danger else p.accent
        val ink = if (!filled) p.text else if (!destructive) p.onAccent
            else if (systemNightMode() && Color.luminance(tint) > .179f) Color.BLACK else Color.WHITE
        return line(label, 16f, ink).apply {
            gravity = Gravity.CENTER
            minHeight = px(50)
            setPadding(px(12), px(10), px(12), px(10))
            background = shape(if (filled) tint else p.bg, 17)
            layoutParams = LinearLayout.LayoutParams(-1,-2).apply { topMargin = px(7) }
            isFocusable = true
            setOnClickListener { if (dialog.isShowing) { dialog.dismiss(); click() } }
        }
    }
    choices.forEach { (label, click) -> list.addView(control(label, false, click)) }
    panel.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1,-2,1f))
    primary?.let { panel.addView(control(it, true, action)) }
    cancel?.let { panel.addView(control(it, false, onCancel)) }
    dialog.setOnCancelListener { onCancel() }
    dialog.setContentView(panel)
    val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) { dialog.dismiss() }
    }
    lifecycle.addObserver(observer)
    dialog.setOnDismissListener { lifecycle.removeObserver(observer) }
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setDimAmount(.42f)
        setGravity(Gravity.BOTTOM)
        attributes = attributes.apply { y = px(18) }
        setWindowAnimations(R.style.SheetMotion)
    }
    dialog.show()
    dialog.window?.setLayout(minOf(px(480), resources.displayMetrics.widthPixels - px(28)), -2)
    return dialog
}
