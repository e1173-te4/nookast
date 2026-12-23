package ru.e1173.nookast.designsystem

import androidx.compose.ui.graphics.Color

/**
 * The nine label colours of PinePods (`LABEL_COLORS`, database/inbox.rs at aea1609) for a light and a
 * dark ground: a small dot needs 3 : 1 against the card, which the web page's own values miss on white.
 */
object NookLabelColors {
    private val light = mapOf(
        "blue" to Color(0xFF2F6FE4),
        "green" to Color(0xFF1E9150),
        "yellow" to Color(0xFFA87B00),
        "orange" to Color(0xFFD9620F),
        "red" to Color(0xFFD93A3A),
        "purple" to Color(0xFF9145D6),
        "pink" to Color(0xFFD43A83),
        "teal" to Color(0xFF0E8A80),
        "gray" to Color(0xFF6B7587),
    )
    private val dark = mapOf(
        "blue" to Color(0xFF6BA6FF),
        "green" to Color(0xFF55D585),
        "yellow" to Color(0xFFF2C740),
        "orange" to Color(0xFFFF9A4D),
        "red" to Color(0xFFFF7A74),
        "purple" to Color(0xFFC28CFF),
        "pink" to Color(0xFFFF82BC),
        "teal" to Color(0xFF45D0C2),
        "gray" to Color(0xFFA3AEC0),
    )

    val names: Set<String> get() = light.keys

    /** A colour this version does not know is shown gray. */
    fun of(name: String, isDark: Boolean): Color {
        val colors = if (isDark) dark else light
        return colors[name.trim().lowercase()] ?: colors.getValue("gray")
    }

    /** The soft ground of a capsule; the name on it keeps the text colour. */
    fun capsule(name: String, isDark: Boolean): Color = of(name, isDark).copy(alpha = if (isDark) 0.24f else 0.15f)
}
