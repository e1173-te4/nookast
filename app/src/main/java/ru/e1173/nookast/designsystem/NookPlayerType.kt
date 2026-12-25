package ru.e1173.nookast.designsystem

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The player's own text roles (design audit 3, guard 2.6; design/tokens/proposal.md §4). The player
 * was approved as it is (DEC-024), so these keep its exact sizes, weights and line heights: each is
 * a partial style merged over the Material style the screen used before, which keeps the result
 * unchanged. The rest of the app uses [NookType].
 */
object NookPlayerType {
    private fun part(size: Float? = null, weight: FontWeight? = null, line: Float? = null, tracking: TextUnit = TextUnit.Unspecified) =
        TextStyle(
            fontSize = size?.sp ?: TextUnit.Unspecified,
            fontWeight = weight,
            lineHeight = line?.sp ?: TextUnit.Unspecified,
            letterSpacing = tracking,
        )

    // Weights alone, over a Material style.
    val regular = part(weight = FontWeight.Normal)
    val medium = part(weight = FontWeight.Medium)
    val semiBold = part(weight = FontWeight.SemiBold)
    val bold = part(weight = FontWeight.Bold)
    val extraBold = part(weight = FontWeight.ExtraBold)

    /** The episode title (npTitle): 750; its size comes from the fitting. */
    val titleWeight = FontWeight(750)

    /** The podcast under the title (npSubtitle). */
    val subtitleLarge = part(22.67f, line = 28f)
    val subtitleStart = part(17f, line = 23f)
    val subtitle = part(15f, FontWeight(550), 21f)

    /** The source popover. */
    val sourceCaption = part(11f, tracking = 0.6.sp)
    val sourceTitle = part(20f, FontWeight.Bold, 24f)
    val sourceBody = part(13f)
    val sourceQuality = part(13f, FontWeight.ExtraBold, tracking = 0.5.sp)
    val sourceMetric = part(15f, FontWeight.Bold)
    val sourceAction = part(15f, FontWeight.SemiBold)

    /** The audio processing panel. */
    val processingTitle = part(20f, FontWeight.ExtraBold, 25f)

    /** The description and chapters. */
    val descriptionLarge = part(18f, line = 25f)
    val descriptionWide = part(16f, line = 22f)
    val description = part(15f, line = 21f)
    val chaptersLarge = part(18f, line = 24f)
    val chapters = part(15f, line = 20f)
    val chaptersFold = part(14f, FontWeight.SemiBold, 19f)
    val chaptersFoldLarge = part(17f, FontWeight.SemiBold, 23f)
    val chapterTimeQuiet = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium)
    fun chapterWeight(current: Boolean) = if (current) FontWeight.Bold else FontWeight.Medium

    /** Detail cards of the description tab. */
    val cardTitle = part(15f, FontWeight.Bold, 20f)
    val cardBadge = part(11f, FontWeight.SemiBold)
    val cardBadgeLarge = part(13f, FontWeight.SemiBold)

    val cardTitleLarge = part(20f, FontWeight.Bold, 25f)

    // Quiet words beside a card's title: the place among the chapters, what is left of one.
    val cardLabel = part(13f, FontWeight.SemiBold, 18f, tracking = 0.02.em)
    val cardLabelLarge = part(16f, FontWeight.SemiBold, 21f, tracking = 0.02.em)

    /** The metadata line of a queue row in the car profile. */
    val metaLarge = part(16f)

    /** A size chosen by fitting (the title shrinks to fit its lines). */
    fun fitted(size: TextUnit) = TextStyle(fontSize = size)
}
