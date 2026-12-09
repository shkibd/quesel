package org.quesel.ui

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import org.quesel.Prefs
import org.quesel.R

/** Appearance settings: light/dark, accent colour, black dark theme, filter over the captured screen. */
object Theming {
    private val ACCENTS = mapOf(
        "blue" to 0xFF0B57D0.toInt(), "teal" to 0xFF006A6A.toInt(), "green" to 0xFF386A20.toInt(),
        "amber" to 0xFFB06000.toInt(), "red" to 0xFFB3261E.toInt(), "pink" to 0xFF9C4167.toInt(),
    )

    private val HEX = Regex("[0-9a-fA-F]{6}")

    fun parseColor(s: String?): Int? {
        val t = s?.trim()?.removePrefix("#") ?: return null
        if (!HEX.matches(t)) return null
        return Color.parseColor("#$t")
    }

    /**
     * Applies the saved day/night choice before the activity's theme is resolved. Done here, not
     * in Application.onCreate, so a process started only for the accessibility service does not
     * load AppCompat at all.
     */
    fun prepare() = AppCompatDelegate.setDefaultNightMode(nightMode())

    /** A custom background decides light or dark itself, so text and accents keep their contrast. */
    fun nightMode() = when (if (Prefs.themeBackground == "custom") customBgMode() else Prefs.themeMode) {
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }

    /**
     * Call right after setTheme, before setContentView. Accent colours are generated from a seed
     * with Material's dynamic colour scheme, which needs Android 12+; on Android 11 the app keeps
     * its default purple scheme.
     */
    fun apply(a: Activity) {
        when (val c = Prefs.themeColor) {
            "wallpaper" -> DynamicColors.applyToActivityIfAvailable(a)
            "default" -> Unit
            else -> (if (c == "custom") parseColor(Prefs.themeCustom) else ACCENTS[c])?.let { seed ->
                DynamicColors.applyToActivityIfAvailable(a, DynamicColorsOptions.Builder().setContentBasedSource(seed).build())
            }
        }
        val dark = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (Prefs.themeBackground == "custom") parseColor(Prefs.themeBgCustom)?.let { bg -> customBackground(a, bg) }
        else if (Prefs.themeBlack && dark) a.theme.applyStyle(R.style.ThemeOverlay_Quesel_Black, true)
    }

    /**
     * A context with the app's theme and accent for windows the accessibility service shows
     * itself (live translation's control and language picker), which have no activity theme.
     */
    fun themed(c: android.content.Context): android.content.Context {
        val base = android.view.ContextThemeWrapper(c, R.style.Theme_Quesel)
        return when (val col = Prefs.themeColor) {
            "wallpaper" -> DynamicColors.wrapContextIfAvailable(base)
            "default" -> base
            else -> (if (col == "custom") parseColor(Prefs.themeCustom) else ACCENTS[col])?.let { seed ->
                DynamicColors.wrapContextIfAvailable(base, DynamicColorsOptions.Builder().setContentBasedSource(seed).build())
            } ?: base
        }
    }

    private fun customBgMode() = if (ColorUtils.calculateLuminance(parseColor(Prefs.themeBgCustom) ?: Color.BLACK) > 0.4) "light" else "dark"

    /**
     * Any background colour: the surface roles of the theme point to Quesel colour resources
     * (ThemeOverlay.Quesel.CustomBackground), whose values are replaced for this activity with
     * Material's resources-loader override (Android 11+). Containers are lifted slightly towards
     * the text colour so fields and cards stay visible.
     */
    private fun customBackground(a: Activity, bg: Int) {
        val on = if (ColorUtils.calculateLuminance(bg) > 0.4) 0xFF1B1B1F.toInt() else 0xFFE6E1E5.toInt()
        fun mix(f: Float) = ColorUtils.blendARGB(bg, on, f)
        val map = mapOf(
            R.color.lr_bg to bg, R.color.lr_bg_high to mix(0.06f), R.color.lr_bg_highest to mix(0.11f),
            R.color.lr_bg_variant to mix(0.16f), R.color.lr_on_bg to on, R.color.lr_on_bg_variant to mix(0.72f),
        )
        @Suppress("RestrictedApi")
        val ok = com.google.android.material.color.ColorResourcesOverride.getInstance()?.applyIfPossible(a, map) == true
        if (ok) a.theme.applyStyle(R.style.ThemeOverlay_Quesel_CustomBackground, true)
    }

    /** The colour filter drawn over the frozen screen, or null for none. Display only. */
    fun captureFilter(): ColorFilter? {
        val kind = Prefs.captureFilter
        val bright = Prefs.captureBrightness / 100f
        if ((kind == "none" || kind == "glow") && bright == 1f) return null
        val m = when (kind) {
            "dim" -> { // towards the dim colour (black by default)
                val c = filterColor("dim"); val a = 0.45f
                ColorMatrix(floatArrayOf(1 - a, 0f, 0f, 0f, Color.red(c) * a, 0f, 1 - a, 0f, 0f, Color.green(c) * a,
                    0f, 0f, 1 - a, 0f, Color.blue(c) * a, 0f, 0f, 0f, 1f, 0f))
            }
            "grey" -> ColorMatrix().apply { setSaturation(0f) }
            "sepia" -> { // luminance in the tone colour, scaled so that white stays light
                val c = filterColor("sepia"); val mx = maxOf(Color.red(c), Color.green(c), Color.blue(c), 1) / 255f
                val r = Color.red(c) / 255f / mx; val g = Color.green(c) / 255f / mx; val b = Color.blue(c) / 255f / mx
                ColorMatrix(floatArrayOf(0.299f * r, 0.587f * r, 0.114f * r, 0f, 0f, 0.299f * g, 0.587f * g, 0.114f * g, 0f, 0f,
                    0.299f * b, 0.587f * b, 0.114f * b, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            }
            "warm", "cool" -> { // colour kept, multiplied by the (brightness-normalised) filter colour
                val c = filterColor(kind); val mx = maxOf(Color.red(c), Color.green(c), Color.blue(c), 1).toFloat()
                scale(Color.red(c) / mx, Color.green(c) / mx, Color.blue(c) / mx)
            }
            "contrast" -> ColorMatrix(floatArrayOf(
                1.6f, 0f, 0f, 0f, -77f, 0f, 1.6f, 0f, 0f, -77f, 0f, 0f, 1.6f, 0f, -77f, 0f, 0f, 0f, 1f, 0f))
            "invert" -> ColorMatrix(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
            "tint" -> { // luminance carried in the tint colour (a duotone from black to the colour)
                val c = filterColor("tint")
                val r = Color.red(c) / 255f; val g = Color.green(c) / 255f; val b = Color.blue(c) / 255f
                ColorMatrix(floatArrayOf(
                    0.299f * r, 0.587f * r, 0.114f * r, 0f, 0f, 0.299f * g, 0.587f * g, 0.114f * g, 0f, 0f,
                    0.299f * b, 0.587f * b, 0.114f * b, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
            }
            else -> ColorMatrix() // "glow": the frame stays as it is; the glow is drawn over it
        }
        // Blend between the unchanged image and the filter by the strength setting.
        val s = if (kind == "none" || kind == "glow") 0f else Prefs.captureStrength / 100f
        val id = ColorMatrix().array; val f = m.array
        val out = ColorMatrix(FloatArray(20) { id[it] + (f[it] - id[it]) * s })
        if (bright != 1f) out.postConcat(scale(bright, bright, bright))
        return ColorMatrixColorFilter(out)
    }

    /** Filters that take a colour: their setting key and default. */
    val FILTER_COLORS = mapOf(
        "dim" to ("capture_dim" to "#000000"), "sepia" to ("capture_sepia" to "#A0784A"),
        "warm" to ("capture_warm" to "#FFB46B"), "cool" to ("capture_cool" to "#9EC5FF"),
        "tint" to ("capture_tint" to "#FF9800"),
    )

    private fun filterColor(kind: String): Int {
        val (key, def) = FILTER_COLORS.getValue(kind)
        return parseColor(Prefs.sp.getString(key, null)) ?: parseColor(def)!!
    }

    private fun scale(r: Float, g: Float, b: Float) = ColorMatrix().apply { setScale(r, g, b, 1f) }

    /** Colour sets for the "Colour glow" filter. */
    val PALETTES = mapOf(
        "prism" to intArrayOf(0xFF5B8DEF.toInt(), 0xFFE2557B.toInt(), 0xFFF4B740.toInt(), 0xFF3DBE8B.toInt()),
        "aurora" to intArrayOf(0xFF3A86FF.toInt(), 0xFF8338EC.toInt(), 0xFFFF006E.toInt(), 0xFF00C2A8.toInt()),
        "sunset" to intArrayOf(0xFFFF7B54.toInt(), 0xFFD7385E.toInt(), 0xFFFFB26B.toInt(), 0xFF7B2CBF.toInt()),
        "ocean" to intArrayOf(0xFF00B4D8.toInt(), 0xFF0077B6.toInt(), 0xFF90E0EF.toInt(), 0xFF4361EE.toInt()),
        "forest" to intArrayOf(0xFF2D6A4F.toInt(), 0xFF95D5B2.toInt(), 0xFFB5E48C.toInt(), 0xFF1B998B.toInt()),
        "candy" to intArrayOf(0xFFFF8FAB.toInt(), 0xFFB8C0FF.toInt(), 0xFFA0E7E5.toInt(), 0xFFFFD6A5.toInt()),
    )

    fun palette(): IntArray = if (Prefs.capturePalette == "custom")
        listOf(Prefs.captureC1, Prefs.captureC2, Prefs.captureC3).mapNotNull { parseColor(it) }.toIntArray().takeIf { it.size >= 2 } ?: PALETTES.getValue("prism") // gradients need two colours
        else PALETTES[Prefs.capturePalette] ?: PALETTES.getValue("prism")

    /**
     * What is drawn over the frozen screen after the colour filter: the soft multi-colour glow
     * of the "Colour glow" filter and film grain (any filter). Rendered once per view size:
     * the glow at 1/8 resolution (it is smooth) and the grain as a small repeating noise tile.
     */
    class Overlay(w: Int, h: Int) {
        private val glow: android.graphics.Bitmap?
        private val glowPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        private val grainPaint: android.graphics.Paint?
        /** The noise tile behind [grainPaint]'s shader; kept so [release] can free it. */
        private val grainTile: android.graphics.Bitmap?
        private val dst = android.graphics.Rect(0, 0, w, h)

        init {
            val kind = Prefs.captureFilter
            glow = if (kind != "glow") null else {
                val gw = maxOf(8, w / 8); val gh = maxOf(8, h / 8)
                val b = android.graphics.Bitmap.createBitmap(gw, gh, android.graphics.Bitmap.Config.ARGB_8888)
                val c = android.graphics.Canvas(b)
                val cols = palette()
                // A diagonal wash through all colours, then soft blobs of each colour on top.
                val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                p.shader = android.graphics.LinearGradient(0f, 0f, gw.toFloat(), gh.toFloat(), cols, null, android.graphics.Shader.TileMode.CLAMP)
                p.alpha = 150; c.drawRect(0f, 0f, gw.toFloat(), gh.toFloat(), p); p.alpha = 255
                val spots = arrayOf(0.12f to 0.15f, 0.88f to 0.3f, 0.25f to 0.62f, 0.8f to 0.85f, 0.5f to 0.45f)
                val r = maxOf(gw, gh) * 0.55f
                for ((i, s) in spots.withIndex()) {
                    val col = cols[i % cols.size]
                    p.shader = android.graphics.RadialGradient(s.first * gw, s.second * gh, r,
                        intArrayOf(col, col and 0x00FFFFFF), null, android.graphics.Shader.TileMode.CLAMP)
                    c.drawCircle(s.first * gw, s.second * gh, r, p)
                }
                b
            }
            glowPaint.alpha = (Prefs.captureStrength / 100f * 0.72f * 255).toInt()
            val grain = if (kind == "none") 0 else Prefs.captureGrain
            grainTile = if (grain <= 0) null else {
                val n = 192
                val rnd = java.util.Random(7)
                val px = IntArray(n * n) { val g = rnd.nextInt(256); Color.rgb(g, g, g) }
                android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888)
            }
            grainPaint = grainTile?.let { tile -> android.graphics.Paint().apply {
                shader = android.graphics.BitmapShader(tile, android.graphics.Shader.TileMode.REPEAT, android.graphics.Shader.TileMode.REPEAT)
                blendMode = android.graphics.BlendMode.OVERLAY
                alpha = (grain / 100f * 0.45f * 255).toInt()
            } }
        }

        val empty get() = glow == null && grainPaint == null

        /** Frees both bitmaps once this overlay is replaced (a view resize) or the view goes away. */
        fun release() {
            glow?.recycle()
            grainTile?.recycle()
        }

        private val glowAlpha = glowPaint.alpha
        private val grainAlpha = grainPaint?.alpha ?: 0

        /** [fade] scales both layers (the opening animation fades them in). */
        fun draw(c: android.graphics.Canvas, fade: Float = 1f) {
            glow?.let { glowPaint.alpha = (glowAlpha * fade).toInt(); c.drawBitmap(it, null, dst, glowPaint) }
            grainPaint?.let { it.alpha = (grainAlpha * fade).toInt(); c.drawRect(dst, it) }
        }
    }
}
