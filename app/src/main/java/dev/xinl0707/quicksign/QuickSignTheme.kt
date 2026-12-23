package dev.xinl0707.quicksign

import android.content.Context
import androidx.activity.ComponentActivity
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.*

internal fun Context.systemNightMode() =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

internal fun Context.themeStyle() = getSharedPreferences("settings", Context.MODE_PRIVATE)
    .getString(ThemePalette.KEY_STYLE, ThemePalette.STYLE_DEFAULT) ?: ThemePalette.STYLE_DEFAULT

internal val ThemePalette.Palette.onAccent: Int
    get() = if (android.graphics.Color.luminance(bg) < .5f && android.graphics.Color.luminance(accent) > .179f)
        android.graphics.Color.BLACK else android.graphics.Color.WHITE

@Composable
internal fun QuickSignTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = remember(context, dark) {
        val p = ThemePalette.palette(context.themeStyle(), dark)
        val base = if (dark) darkColorScheme() else lightColorScheme()
        base.copy(
            primary = Color(p.accent), onPrimary = Color(p.onAccent), primaryVariant = Color(p.accent),
            background = Color(p.bg), onBackground = Color(p.text),
            surfaceContainer = Color(p.card), onSurfaceContainer = Color(p.text),
            onSurfaceVariantSummary = Color(p.sub), error = Color(p.danger)
        )
    }
    MiuixTheme(colors = colors, content = content)
}

internal fun SettingsActivity.switchRow(
    label: String, sub: String?, initial: Boolean, onChange: (Boolean) -> Unit
) = ComposeView(this).apply {
    var checked by mutableStateOf(initial)
    setContent {
        QuickSignTheme {
            SuperSwitch(
                title = label, summary = sub, checked = checked,
                insideMargin = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
                onCheckedChange = {
                    checked = it
                    onChange(it)
                }
            )
        }
    }
}

internal fun ComponentActivity.styleSystemBars(dark: Boolean) {
    androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = !dark
        isAppearanceLightNavigationBars = !dark
    }
}

/** Internal, single-use preview. Launcher intents cannot fabricate a success screen. */
internal object AnimationPreview {
    private var next: String? = null
    fun request(name: String) { next = name }
    fun take(): String? = next.also { next = null }
}
