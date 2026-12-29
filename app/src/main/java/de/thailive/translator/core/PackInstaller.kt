package de.thailive.translator.core

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

enum class PackError { OFFLINE, WIFI_LOST, STALLED, SERVER, LOGIN_REQUIRED, INTERRUPTED, CHECKSUM, NOT_SAVED, CANCELLED, OTHER }

class PackException(val error: PackError, detail: String = "") : IOException("$error $detail".trim())

interface Pack {
    val label: String
    val estimatedBytes: Long
    fun isInstalled(): Boolean

    /** Blocks until installed; throws on failure. [progress] reports 0..1 if known. */
    fun install(progress: (Float) -> Unit, cancelled: () -> Boolean)
}

data class InstallProgress(
    val done: Int,
    val total: Int,
    val current: String,
    val currentFraction: Float,
    val attempt: Int,
) {
    val overall: Float get() = if (total == 0) 1f else (done + currentFraction.coerceIn(0f, 1f)) / total
}

data class InstallSummary(
    val installed: Int,
    val failed: List<String>,
    val cancelled: Boolean,
    val lastError: PackError?,
    /** Technical detail for a bug report. */
    val lastDetail: String? = null,
) {
    val complete: Boolean get() = failed.isEmpty() && !cancelled
}

object StorageCheck {
    const val RESERVE_BYTES = 500_000_000L

    fun remainingBytes(packs: List<Pack>): Long = packs.filterNot { it.isInstalled() }.sumOf { it.estimatedBytes }

    fun missingBytes(needed: Long, free: Long): Long =
        if (needed == 0L) 0L else (needed + RESERVE_BYTES - free).coerceAtLeast(0L)
}

/**
 * Installs packs one after the other. Finished packs are skipped, so running
 * it again continues where the last run stopped.
 */
class PackInstaller(
    private val attempts: Int = 3,
    private val giveUpAfterFailuresInARow: Int = 3,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    fun run(
        packs: List<Pack>,
        cancelled: () -> Boolean = { false },
        onProgress: (InstallProgress) -> Unit = {},
    ): InstallSummary {
        val failed = ArrayList<String>()
        var installed = 0
        var failuresInARow = 0
        var lastError: PackError? = null
        var lastDetail: String? = null

        for ((index, pack) in packs.withIndex()) {
            if (cancelled()) return InstallSummary(installed, failed, true, lastError, lastDetail)
            if (failuresInARow >= giveUpAfterFailuresInARow) {
                packs.drop(index).filterNot { it.isInstalled() }.mapTo(failed) { it.label }
                break
            }
            onProgress(InstallProgress(index, packs.size, pack.label, 0f, 1))
            if (pack.isInstalled()) { installed++; continue }

            var ok = false
            for (attempt in 1..attempts) {
                try {
                    pack.install(
                        { onProgress(InstallProgress(index, packs.size, pack.label, it, attempt)) },
                        cancelled,
                    )
                    ok = pack.isInstalled()
                    if (!ok) { lastError = PackError.NOT_SAVED; lastDetail = null }
                } catch (e: Exception) {
                    if (cancelled()) return InstallSummary(installed, failed, true, lastError, lastDetail)
                    lastDetail = e.message ?: e.javaClass.simpleName
                    lastError = when (e) {
                        is PackException -> e.error
                        is UnknownHostException, is ConnectException, is SocketTimeoutException -> PackError.OFFLINE
                        is IOException -> PackError.INTERRUPTED
                        else -> PackError.OTHER
                    }
                }
                if (ok) break
                if (attempt < attempts) pause(2_000L * attempt)
            }
            if (ok) { installed++; failuresInARow = 0 } else { failed.add(pack.label); failuresInARow++ }
        }
        return InstallSummary(installed, failed, false, lastError, lastDetail)
    }
}
