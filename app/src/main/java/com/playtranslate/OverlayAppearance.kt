package com.playtranslate

/** How a translation overlay box paints behind its text. */
enum class OverlayBoxStyle {
    /** Detect the original letter pixels and paint only those with the bubble color. */
    SMART_CLEAN,
    /** Solid rectangle filled with the dominant bubble color. */
    SOLID,
    /** Solid rectangle with rounded corners. */
    ROUNDED,
}

/** Font family used for translation overlay text. */
enum class OverlayFontChoice {
    DEFAULT,
    SANS_SERIF,
    LIGHT,
    THIN,
    CONDENSED,
    MEDIUM,
    BLACK,
    SERIF,
    MONOSPACE,
    CASUAL,
    CURSIVE,
}
