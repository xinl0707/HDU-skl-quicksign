package dev.xinl0707.quicksign

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal fun launcherIcon(style: String) = when (style) {
    ThemePalette.STYLE_GUOCHAO -> R.drawable.ic_launcher_guochao
    ThemePalette.STYLE_WOOD -> R.drawable.ic_launcher_wood
    ThemePalette.STYLE_GRAPHITE -> R.drawable.ic_launcher_graphite
    ThemePalette.STYLE_AURORA -> R.drawable.ic_launcher_aurora
    else -> R.drawable.ic_launcher
}

// MainActivity remains enabled. Older Android versions must enable the new entry first.
internal fun Context.changeLauncherStyle(style: String) {
    require(style in ThemePalette.STYLES)
    val changes = ThemePalette.STYLES.sortedBy { it != style }.map {
        val component = ComponentName(packageName, "$packageName.launcher.$it")
        val state = if (it == style) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        component to state
    }
    val flags = PackageManager.DONT_KILL_APP
    if (Build.VERSION.SDK_INT >= 33) {
        packageManager.setComponentEnabledSettings(changes.map { (component, state) ->
            PackageManager.ComponentEnabledSetting(component, state, flags)
        })
    } else {
        for ((component, state) in changes) packageManager.setComponentEnabledSetting(component, state, flags)
    }
}
