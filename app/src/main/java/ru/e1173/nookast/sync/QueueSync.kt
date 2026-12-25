package ru.e1173.nookast.sync

sealed interface QueueMutation {
    val operationId: String

    data class Add(
        val episodeId: Int,
        val destinationIndex: Int? = null,
        override val operationId: String,
    ) : QueueMutation

    data class Remove(
        val episodeId: Int,
        override val operationId: String,
    ) : QueueMutation

    /** [above]: the rows over its new place as the user saw them, top first. The queue may have changed since. */
    data class Move(
        val episodeId: Int,
        val above: List<Int>,
        override val operationId: String,
    ) : QueueMutation

    data class Clear(
        override val operationId: String,
    ) : QueueMutation
}
