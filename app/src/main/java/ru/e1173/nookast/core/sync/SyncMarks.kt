package ru.e1173.nookast.core.sync

import java.util.concurrent.ConcurrentHashMap

/** One-off engine checks that must not repeat on every pass, keyed per account (BL-005). */
interface SyncMarks {
    fun isDone(key: String): Boolean

    fun markDone(key: String)

    class InMemory : SyncMarks {
        private val done = ConcurrentHashMap.newKeySet<String>()

        override fun isDone(key: String) = key in done

        override fun markDone(key: String) {
            done += key
        }
    }
}
