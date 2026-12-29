package de.thailive.translator.device

import android.app.DownloadManager
import android.content.Context

/**
 * ML Kit hands its downloads to Android's download manager and says nothing
 * about them. An app sees its own entries there, and in this app only ML Kit
 * creates any, so this shows what a silent ML Kit download is waiting for.
 */
class SystemDownloads(context: Context) {
    class State(val bytes: Long, val total: Long, val detail: String)

    private val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager

    private fun <T> unfinished(read: (id: Long, status: Int, reason: Int, bytes: Long, total: Long) -> T): List<T> = try {
        val result = ArrayList<T>()
        manager?.query(DownloadManager.Query())?.use { c ->
            fun column(name: String) = c.getColumnIndexOrThrow(name)
            while (c.moveToNext()) {
                val status = c.getInt(column(DownloadManager.COLUMN_STATUS))
                if (status == DownloadManager.STATUS_SUCCESSFUL) continue
                result.add(
                    read(
                        c.getLong(column(DownloadManager.COLUMN_ID)), status,
                        c.getInt(column(DownloadManager.COLUMN_REASON)),
                        c.getLong(column(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                        c.getLong(column(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                    ),
                )
            }
        }
        result
    } catch (e: RuntimeException) {
        emptyList()
    }

    /** Null if Android has no unfinished download of this app. */
    fun state(): State? = unfinished { _, status, reason, bytes, total -> State(bytes, total, describe(status, reason)) }.lastOrNull()

    fun removeUnfinished() {
        val ids = unfinished { id, _, _, _, _ -> id }
        try {
            if (ids.isNotEmpty()) manager?.remove(*ids.toLongArray())
        } catch (e: RuntimeException) {
            // The next attempt reports the problem.
        }
    }

    private fun describe(status: Int, reason: Int) = when (status) {
        DownloadManager.STATUS_PENDING -> "pending"
        DownloadManager.STATUS_RUNNING -> "running"
        DownloadManager.STATUS_PAUSED -> when (reason) {
            DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "waiting for network"
            DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "waiting for Wi-Fi"
            DownloadManager.PAUSED_WAITING_TO_RETRY -> "waiting to retry"
            else -> "paused $reason"
        }
        else -> "failed $reason"
    }
}
