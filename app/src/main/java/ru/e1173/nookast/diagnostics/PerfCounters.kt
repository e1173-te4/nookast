package ru.e1173.nookast.diagnostics

import java.util.concurrent.atomic.AtomicLong

/** What the frame log reports next to the frames (BL-102). Cheap enough to count always. */
internal object PerfCounters {
    val coverMemory = AtomicLong()
    val coverDisk = AtomicLong()
    val coverNetwork = AtomicLong()

    /** Time spent checking the cached files before decoding. */
    val coverCheckNs = AtomicLong()
    val coverDecodeNs = AtomicLong()

    /** Times a source side was longer than [LARGE_SOURCE_PX]: a full-size original, not a thumbnail. */
    val coverLarge = AtomicLong()

    /** Times the subscription list was handed to the screen again. */
    val listUpdates = AtomicLong()

    const val LARGE_SOURCE_PX = 512

    data class Snapshot(
        val coverMemory: Long = 0,
        val coverDisk: Long = 0,
        val coverNetwork: Long = 0,
        val coverCheckNs: Long = 0,
        val coverDecodeNs: Long = 0,
        val coverLarge: Long = 0,
        val listUpdates: Long = 0,
        val gc: Long = 0,
        val blockingGc: Long = 0,
    ) {
        fun since(from: Snapshot): String =
            "art mem/disk/net=${coverMemory - from.coverMemory}/${coverDisk - from.coverDisk}/${coverNetwork - from.coverNetwork} " +
                "large=${coverLarge - from.coverLarge} check=${(coverCheckNs - from.coverCheckNs) / 1_000_000} " +
                "decode=${(coverDecodeNs - from.coverDecodeNs) / 1_000_000} list=${listUpdates - from.listUpdates} " +
                "gc=${gc - from.gc}/${blockingGc - from.blockingGc}"
    }

    fun snapshot(gc: Long = 0, blockingGc: Long = 0) = Snapshot(
        coverMemory.get(), coverDisk.get(), coverNetwork.get(), coverCheckNs.get(), coverDecodeNs.get(),
        coverLarge.get(), listUpdates.get(), gc, blockingGc,
    )
}
