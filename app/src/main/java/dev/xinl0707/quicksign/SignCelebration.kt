package dev.xinl0707.quicksign

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator

/** One drawing pass, no child views or per-frame particle allocation. */
internal class SignCelebration(context: Context, accent: Int, success: Int) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val colors = intArrayOf(accent, success, 0xffffbc50.toInt(), 0xff83beff.toInt())
    private val unit = resources.displayMetrics.density
    private var t = 0f
    private val timeline = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1050
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedFraction; invalidate() }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { visibility = INVISIBLE }
        })
    }

    init {
        visibility = INVISIBLE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun play() {
        stop()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        t = 0f
        visibility = VISIBLE
        timeline.start()
    }

    fun stop() {
        timeline.cancel()
        visibility = INVISIBLE
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        for (i in 0 until 32) {
            val u = (t - i % 4 * .035f) / .89f
            if (u !in 0f..1f) continue
            val side = if (i % 2 == 0) -1 else 1
            val x = width * (.5f + side * (.14f + u * (.24f + (i * 7 % 11) * .045f)))
            val y = height * (.34f - (.58f + i * 13 % 17 * .029f) * u + 1.25f * u * u)
            val size = unit * (2 + i % 4)
            ink.color = colors[(i / 2) % colors.size]
            ink.alpha = (255 * ((1f - u) * 3f).coerceIn(0f, 1f)).toInt()
            canvas.save()
            canvas.rotate(side * (i * 31 + u * 420), x, y)
            canvas.drawRoundRect(x - size, y - size / 2, x + size, y + size / 2, unit, unit, ink)
            canvas.restore()
        }
    }
}
