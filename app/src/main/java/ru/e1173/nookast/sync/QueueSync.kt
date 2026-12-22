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

    data class Move(
        val episodeId: Int,
        val destinationIndex: Int,
        override val operationId: String,
    ) : QueueMutation

    data class Clear(
        override val operationId: String,
    ) : QueueMutation
}
