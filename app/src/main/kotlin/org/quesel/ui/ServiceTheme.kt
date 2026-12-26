package org.quesel.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.settings.ThemeBackground
import org.quesel.core.settings.ThemeColor

/**
 * A context with the app's full theme for windows the accessibility service shows itself
 * (strips, bubble, controls, pins), which have no activity theme: the saved day/night mode,
 * accent, black dark theme and custom background all apply as they do in activities.
 */
internal fun serviceTheme(c: Context): Context {
    val mask = Configuration.UI_MODE_NIGHT_MASK
    val config = Configuration(c.resources.configuration)
    config.uiMode = (config.uiMode and mask.inv()) or when (Theming.nightMode()) {
        AppCompatDelegate.MODE_NIGHT_NO -> Configuration.UI_MODE_NIGHT_NO
        AppCompatDelegate.MODE_NIGHT_YES -> Configuration.UI_MODE_NIGHT_YES
        else -> config.uiMode and mask
    }
    // A dialog opened with this context needs the service's own window manager: it alone holds the
    // token that lets the service add windows, and a configuration context has a manager without it.
    val windows = c.getSystemService(Context.WINDOW_SERVICE)
    var ctx: Context = object : ContextThemeWrapper(c.createConfigurationContext(config), R.style.Theme_Quesel) {
        override fun getSystemService(name: String): Any? = if (name == WINDOW_SERVICE) windows else super.getSystemService(name)
    }
    ctx = when (val col = Prefs.themeColor) {
        ThemeColor.WALLPAPER -> DynamicColors.wrapContextIfAvailable(ctx)
        ThemeColor.DEFAULT -> ctx
        else -> Theming.accentSeed(col)?.let { seed ->
            DynamicColors.wrapContextIfAvailable(ctx, DynamicColorsOptions.Builder().setContentBasedSource(seed).build())
        } ?: ctx
    }
    val dark = (ctx.resources.configuration.uiMode and mask) == Configuration.UI_MODE_NIGHT_YES
    val bg = if (Prefs.themeBackground == ThemeBackground.CUSTOM) Theming.parseColor(Prefs.themeBgCustom) else null
    if (bg != null) {
        @Suppress("RestrictedApi")
        val wrapped = com.google.android.material.color.ColorResourcesOverride.getInstance()
            ?.wrapContextIfPossible(ctx, Theming.backgroundRoles(bg))
        if (wrapped != null && wrapped !== ctx) {
            ctx = wrapped
            ctx.theme.applyStyle(R.style.ThemeOverlay_Quesel_CustomBackground, true)
        }
    } else if (Prefs.themeBlack && dark) {
        ctx.theme.applyStyle(R.style.ThemeOverlay_Quesel_Black, true)
    }
    return ctx
}
