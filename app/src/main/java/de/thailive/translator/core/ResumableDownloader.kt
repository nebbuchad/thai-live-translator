package de.thailive.translator.core

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Downloads one file. Partial data stays in "<name>.part", so the next call
 * continues there. If the server names a SHA-256 (Hugging Face sends it as
 * X-Linked-Etag), the finished file is checked against it.
 */
class ResumableDownloader(
    private val requireHttps: Boolean = true,
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000,
) {
    fun download(
        url: String,
        target: File,
        progress: (Long, Long) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ) {
        if (target.exists()) return
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        val offset = part.length()
        val (connection, sha256) = open(URL(url), offset)
        try {
            val status = connection.responseCode
            if (status == HTTP_RANGE_NOT_SATISFIABLE) {
                part.delete()
                throw PackException(PackError.INTERRUPTED, "range not satisfiable")
            }
            if (status == 401 || status == 403) throw PackException(PackError.LOGIN_REQUIRED, "HTTP $status")
            if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) {
                throw PackException(PackError.SERVER, "HTTP $status")
            }
            val start = if (status == HttpURLConnection.HTTP_PARTIAL) offset else 0L
            val length = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            val total = if (length >= 0) start + length else -1L

            var written = start
            connection.inputStream.use { input ->
                FileOutputStream(part, start > 0).use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        if (cancelled()) throw PackException(PackError.CANCELLED)
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        written += n
                        progress(written, total)
                    }
                    output.fd.sync()
                }
            }
            if (total >= 0 && written != total) throw PackException(PackError.INTERRUPTED, "$written of $total bytes")
        } finally {
            connection.disconnect()
        }
        if (sha256 != null && sha256(part) != sha256) {
            part.delete()
            throw PackException(PackError.CHECKSUM)
        }
        if (!part.renameTo(target)) throw PackException(PackError.NOT_SAVED)
    }

    /** Follows redirects by hand, because the checksum is on the first answer only. */
    private fun open(first: URL, offset: Long): Pair<HttpURLConnection, String?> {
        var url = first
        var sha256: String? = null
        repeat(MAX_REDIRECTS) {
            if (requireHttps && url.protocol != "https") throw PackException(PackError.SERVER, "not https")
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
            val status = c.responseCode
            if (sha256 == null) {
                sha256 = c.getHeaderField("X-Linked-Etag")?.trim('"')?.lowercase()?.takeIf { SHA256.matches(it) }
            }
            if (status !in REDIRECTS) return c to sha256
            val location = c.getHeaderField("Location")
            c.disconnect()
            url = URL(url, location ?: throw PackException(PackError.SERVER, "redirect without target"))
        }
        throw PackException(PackError.SERVER, "too many redirects")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MAX_REDIRECTS = 6
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
