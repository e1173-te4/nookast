package ru.e1173.nookast.core.sync

import java.util.concurrent.ConcurrentHashMap

/** One-off engine checks that must not repeat on every pass, keyed per account (BL-005). */
interface SyncMarks {
    fun isDone(key: String): Boolean

    fun markDone(key: String)

    /** When [key] was stamped (wall time, ms), or null: the first sighting of something to confirm later. */
    fun stampedAt(key: String): Long?

    fun stamp(key: String, atMs: Long)

    fun forget(key: String)

    class InMemory : SyncMarks {
        private val done = ConcurrentHashMap.newKeySet<String>()
        private val stamps = ConcurrentHashMap<String, Long>()

        override fun isDone(key: String) = key in done

        override fun markDone(key: String) {
            done += key
        }

        override fun stampedAt(key: String): Long? = stamps[key]

        override fun stamp(key: String, atMs: Long) {
            stamps[key] = atMs
        }

        override fun forget(key: String) {
            done -= key
            stamps -= key
        }
    }
}
