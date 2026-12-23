package dev.xinl0707.quicksign

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.webkit.WebView

internal fun WebView.roundCorners(): WebView = apply {
    val radius = resources.displayMetrics.density * 20f
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }
    clipToOutline = true
}
