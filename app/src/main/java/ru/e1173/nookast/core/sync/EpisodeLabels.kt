package ru.e1173.nookast.core.sync

import ru.e1173.nookast.data.local.EpisodeLabelEntity
import ru.e1173.nookast.data.local.HiddenLabelEntity

/** A server label as the lists and the episode card show it; [color] is the server's word for it. */
data class EpisodeLabel(val name: String, val color: String)

/**
 * The labels by episode, in the server's order by name. The one behind «Not listening» is a service mark
 * and is left out (DEC-094): it is found the way the sync finds it, by name and by the id it remembers.
 */
internal fun shownLabels(rows: List<EpisodeLabelEntity>, hidden: HiddenLabelEntity?): Map<Int, List<EpisodeLabel>> {
    val hiddenNames = hidden?.name?.let(::listOf) ?: defaultHiddenLabelNames
    return rows
        .filterNot { row ->
            row.labelId == hidden?.labelId || row.labelId == hidden?.renameFrom || hiddenNames.any { it.equals(row.name, ignoreCase = true) }
        }
        .sortedWith(compareBy({ it.name.lowercase() }, { it.labelId }))
        .groupBy({ it.episodeId }, { EpisodeLabel(it.name, it.color) })
}
