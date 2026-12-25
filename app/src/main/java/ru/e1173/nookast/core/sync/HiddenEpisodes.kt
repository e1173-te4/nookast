package ru.e1173.nookast.core.sync

import java.text.Normalizer
import java.util.Locale

/**
 * Names the server label behind «Not listening» gets when the user chose none (DEC-092), by language.
 * Every device looks for all of them, so a Russian phone and an English tablet share one label.
 */
private val HIDDEN_LABEL_NAMES = linkedMapOf("ru" to "не буду слушать", "en" to "not going to listen")

internal val defaultHiddenLabelNames: Collection<String> get() = HIDDEN_LABEL_NAMES.values

fun defaultHiddenLabelName(language: String = Locale.getDefault().language): String =
    HIDDEN_LABEL_NAMES[language] ?: HIDDEN_LABEL_NAMES.getValue("en")

/** The server counts Unicode characters after trimming (handlers/inbox.rs at aea1609, `LabelRequest`). */
const val HIDDEN_LABEL_MAX = 64

fun hiddenLabelLength(text: String): Int = text.codePointCount(0, text.length)

/** What the field lets in: one line, no control characters, no more than the server takes. */
fun hiddenLabelInput(text: String): String {
    val line = text.replace(LINE_BREAKS, " ").filterNot(Char::isISOControl)
    return if (hiddenLabelLength(line) <= HIDDEN_LABEL_MAX) line else line.substring(0, line.offsetByCodePoints(0, HIDDEN_LABEL_MAX))
}

/** The name as the server would store it, or null when it would refuse it. */
fun hiddenLabelName(text: String): String? = hiddenLabelInput(text.trim()).trim().ifEmpty { null }

/** The name without case and accents: MySQL may take «е» and «ё» for one letter, PostgreSQL does not (BL-080). */
internal fun looseLabelName(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFD).replace(ACCENTS, "").lowercase(Locale.ROOT)

/** «й» is a letter of its own for the collations too. */
private val ACCENTS = Regex("(?<![иИ])\\p{Mn}")

private val LINE_BREAKS = Regex("[\\r\\n\\t]+")

/** One of the server's label colors (`LABEL_COLORS`, database/inbox.rs at aea1609). */
internal const val HIDDEN_LABEL_COLOR = "red"

/** To be renamed: a label whose id was never read; it is found by its text, or by the usual names if none was chosen. */
internal const val HIDDEN_LABEL_UNSEEN = 0

/** Where to look for a label to be renamed whose id was never read ([HiddenLabelEntity.renameFromNames]). */
internal fun renameCandidates(texts: String?): List<String> =
    texts.orEmpty().split("\n").flatMap { if (it.isEmpty()) defaultHiddenLabelNames else listOf(it) }

/** The key of a failed label read in [SyncReport.failures]; no intent waits for it. */
internal const val HIDDEN_READ = "hidden read"

/** The label as the settings show it; [marked] episodes would be asked about when it changes. */
data class HiddenLabelChoice(val name: String, val marked: Int)

/** What it takes to put a hidden episode back: its place in Up Next (null: not queued), and whether it was [dismissed] from the inbox. */
data class HiddenEpisodeUndo(val episodeId: Int, val queueIndex: Int?, val dismissed: Boolean = false)

/** «Not listening» as the lists see it; without labels on the server nothing is hidden. */
data class HiddenEpisodes(val available: Boolean = false, val ids: Set<Int> = emptySet())

/** Labels and the inbox came with PinePods 0.9.3; an unknown version is taken for an older one. */
internal fun keepsHiddenEpisodes(version: String?): Boolean = serverAtLeast(version, 9, 3) ?: false

/** `listening_report` came with PinePods 0.9.3; an unknown version is taken for an older one. */
internal fun keepsListeningReport(version: String?): Boolean = serverAtLeast(version, 9, 3) ?: false

/** Whether PinePods [version] is 0.[minor].[patch] or later; null when it cannot be read. */
internal fun serverAtLeast(version: String?, minor: Int, patch: Int): Boolean? {
    val parts = version?.trim()?.removePrefix("v")?.split('.')?.map { it.takeWhile(Char::isDigit).toIntOrNull() } ?: return null
    val major = parts.getOrNull(0) ?: return null
    val ownMinor = parts.getOrNull(1) ?: 0
    return major > 0 || ownMinor > minor || (ownMinor == minor && (parts.getOrNull(2) ?: 0) >= patch)
}
