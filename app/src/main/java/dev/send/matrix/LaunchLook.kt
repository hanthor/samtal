package dev.send.matrix

import android.app.Activity
import android.app.UiModeManager

/**
 * What Android draws of Send before Send runs: the launch screen and the empty window behind it. Android remembers both
 * of these, so the next start already looks like Settings → Choose theme and Wallpaper colors, without a flash of white.
 */
internal object LaunchLook {
    fun nightMode(theme: ThemeChoice): Int = when (theme) {
        ThemeChoice.System -> UiModeManager.MODE_NIGHT_AUTO
        ThemeChoice.Light -> UiModeManager.MODE_NIGHT_NO
        ThemeChoice.Dark -> UiModeManager.MODE_NIGHT_YES
    }

    fun follow(activity: Activity, settings: SendSettings) {
        activity.getSystemService(UiModeManager::class.java).setApplicationNightMode(nightMode(settings.theme.value))
        activity.splashScreen.setSplashScreenTheme(if (settings.wallpaperColors.value) R.style.Theme_Send_Wallpaper else R.style.Theme_Send)
    }
}
