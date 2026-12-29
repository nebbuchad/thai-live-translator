package de.thailive.translator.core

/** Notices when a download makes no headway. A slow one may take as long as it needs. */
class StallWatch(private val limitMs: Long, private var changedAt: Long) {
    private var last = -1L

    /** [bytes] so far, or -1 if unknown. True if nothing has changed for too long. */
    fun stalled(bytes: Long, now: Long): Boolean {
        if (bytes != last) { last = bytes; changedAt = now }
        return now - changedAt >= limitMs
    }
}
