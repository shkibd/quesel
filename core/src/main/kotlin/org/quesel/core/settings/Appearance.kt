package org.quesel.core.settings

/** Each [wire] is a stored setting value; an unknown value falls back to the default named on the enum. */
enum class ThemeMode(val wire: String) {
    SYSTEM("system"), // unknown or empty follows the system
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun of(wire: String?): ThemeMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** Accent colour of the theme; [wire] is the `theme_color` setting. Unknown: [DEFAULT] (Quesel purple). */
enum class ThemeColor(val wire: String) {
    WALLPAPER("wallpaper"),
    DEFAULT("default"),
    BLUE("blue"),
    TEAL("teal"),
    GREEN("green"),
    AMBER("amber"),
    RED("red"),
    PINK("pink"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(wire: String?): ThemeColor? = entries.firstOrNull { it.wire == wire }
    }
}

/** Theme surfaces or a custom background; [wire] is the `theme_background` setting. Unknown: [DEFAULT]. */
enum class ThemeBackground(val wire: String) {
    DEFAULT("default"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(wire: String?): ThemeBackground? = entries.firstOrNull { it.wire == wire }
    }
}

/** The colour filter over the frozen screen; [wire] is the `capture_filter` setting. Unknown: [NONE]. Display only. */
enum class CaptureFilter(val wire: String) {
    NONE("none"),
    GLOW("glow"),
    DIM("dim"),
    GREY("grey"),
    SEPIA("sepia"),
    WARM("warm"),
    COOL("cool"),
    CONTRAST("contrast"),
    INVERT("invert"),
    TINT("tint"),
    ;

    companion object {
        fun of(wire: String?): CaptureFilter? = entries.firstOrNull { it.wire == wire }
    }
}

/** The colour set of the "Colour glow" filter; [wire] is the `capture_palette` setting. Unknown: [PRISM]. */
enum class CapturePalette(val wire: String) {
    PRISM("prism"),
    AURORA("aurora"),
    SUNSET("sunset"),
    OCEAN("ocean"),
    FOREST("forest"),
    CANDY("candy"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(wire: String?): CapturePalette? = entries.firstOrNull { it.wire == wire }
    }
}

/** Quesel's overlay bubble or Android's system bubble; [wire] is the `bubble_style` setting. Unknown: [OVERLAY]. */
enum class BubbleStyle(val wire: String) {
    OVERLAY("overlay"),
    SYSTEM("system"),
    ;

    companion object {
        fun of(wire: String?): BubbleStyle? = entries.firstOrNull { it.wire == wire }
    }
}

/** The colour of a line drawn over the screen (`outline_color`, `lasso_color`). Unknown: the setting's default. */
enum class LineTint(val wire: String) {
    /** The theme's accent colours, line and glow. */
    THEME("theme"),
    /** A white line that glows in the theme's accent colours. */
    WHITE("white"),
    CUSTOM("custom"),
    ;

    companion object {
        fun of(wire: String?): LineTint? = entries.firstOrNull { it.wire == wire }
    }
}
