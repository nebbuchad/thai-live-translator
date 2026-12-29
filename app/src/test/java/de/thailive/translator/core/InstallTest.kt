package de.thailive.translator.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.concurrent.thread

class InstallTest {
    private class Fake(override val label: String, var failures: Int = 0, var there: Boolean = false) : Pack {
        override val estimatedBytes = 100L
        var calls = 0
        override fun isInstalled() = there
        override fun install(progress: (Float) -> Unit, cancelled: () -> Boolean) {
            calls++
            if (failures-- > 0) throw IOException("offline")
            progress(1f); there = true
        }
    }
    private val installer = PackInstaller(pause = {})

    @Test fun retriesAndSkipsFinishedPacks() {
        val a = Fake("a", there = true); val b = Fake("b", failures = 2); val c = Fake("c")
        val result = installer.run(listOf(a, b, c))
        assertTrue(result.complete)
        assertEquals(listOf(0, 3, 1), listOf(a.calls, b.calls, c.calls))
    }

    @Test fun secondRunContinues() {
        val packs = listOf(Fake("a"), Fake("b", failures = 3), Fake("c"))
        assertEquals(listOf("b"), installer.run(packs).failed)
        assertTrue(installer.run(packs).complete)
        assertEquals(1, packs[0].calls)
    }

    @Test fun givesUpWhenOffline() {
        val packs = (1..10).map { Fake("p$it", failures = 99) }
        val r = installer.run(packs)
        assertEquals(10, r.failed.size)
        assertEquals(9, packs.sumOf { it.calls })
        assertEquals(PackError.INTERRUPTED, r.lastError)
    }

    @Test fun cancel() {
        var stop = false
        val packs = listOf(Fake("a"), Fake("b"))
        val r = installer.run(packs, { stop }) { if (it.currentFraction == 1f) stop = true }
        assertTrue(r.cancelled); assertEquals(0, packs[1].calls)
    }

    @Test fun slowIsNotStalled() {
        val w = StallWatch(100, 0)
        assertFalse(w.stalled(-1, 90))
        assertFalse(w.stalled(10, 95))
        assertFalse(w.stalled(20, 190))
        assertFalse(w.stalled(20, 289))
        assertTrue(w.stalled(20, 290))
    }

    @Test fun stallsWhenNothingEverStarts() { assertTrue(StallWatch(100, 0).stalled(-1, 100)) }

    @Test fun storage() {
        assertEquals(100L, StorageCheck.remainingBytes(listOf(Fake("a", there = true), Fake("b"))))
        assertEquals(0L, StorageCheck.missingBytes(0, 0))
        assertEquals(0L, StorageCheck.missingBytes(1_000_000_000, 1_500_000_000))
        assertEquals(500_000_000L, StorageCheck.missingBytes(1_000_000_000, 1_000_000_000))
    }

    @Test fun models() {
        assertEquals(SpeechModel.ACCURATE, SpeechModel.recommendedFor(7_700_000_000))
        assertEquals(SpeechModel.FAST, SpeechModel.recommendedFor(5_600_000_000))
    }

    // Downloader against a real local HTTP server
    private val data = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private var announced = sha
    private val ranges = ArrayList<String?>()
    private var cutAt = -1
    private lateinit var server: ServerSocket
    private lateinit var dir: File
    private val downloader = ResumableDownloader(requireHttps = false)
    private val url get() = "http://127.0.0.1:${server.localPort}/model"

    /** A very small HTTP server: /model redirects to /file, which understands Range. */
    private fun answer(socket: Socket) = socket.use {
        val lines = generateSequence(it.getInputStream().bufferedReader().let { r -> { r.readLine() } }) .takeWhile { l -> l.isNotEmpty() }.toList()
        val out = it.getOutputStream()
        fun head(status: String, vararg headers: String) =
            out.write(("HTTP/1.1 $status\r\n" + headers.joinToString("") { h -> "$h\r\n" } + "Connection: close\r\n\r\n").toByteArray())
        if (lines[0].contains(" /model ")) {
            head("302 Found", "X-Linked-Etag: \"$announced\"", "Location: /file", "Content-Length: 0")
            return@use
        }
        val range = lines.firstOrNull { l -> l.startsWith("Range:", true) }?.substringAfter(":")?.trim()
        ranges.add(range)
        val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        head(if (range == null) "200 OK" else "206 Partial Content", "Content-Length: ${data.size - from}")
        out.write(data, from, (if (cutAt > from) cutAt else data.size) - from)
        out.flush()
    }

    @Before fun up() {
        dir = Files.createTempDirectory("dl").toFile()
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { try { while (true) answer(server.accept()) } catch (_: IOException) {} }
    }
    @After fun down() { server.close(); dir.deleteRecursively() }

    @Test fun downloadsAndChecks() {
        val f = File(dir, "a/model")
        downloader.download(url, f)
        assertArrayEquals(data, f.readBytes())
        assertFalse(File(f.path + ".part").exists())
    }

    @Test fun resumesAfterABrokenConnection() {
        val f = File(dir, "model"); cutAt = 120_000
        try { downloader.download(url, f); fail() } catch (_: IOException) {}
        val got = File(f.path + ".part").length()
        assertTrue("$got", got in 1..120_000); assertFalse(f.exists())
        cutAt = -1
        downloader.download(url, f)
        assertArrayEquals(data, f.readBytes())
        assertEquals(listOf(null, "bytes=$got-"), ranges)
    }

    @Test fun wrongChecksumIsRejected() {
        announced = "0".repeat(64)
        val f = File(dir, "model")
        try { downloader.download(url, f); fail() } catch (e: IOException) { assertEquals(PackError.CHECKSUM, (e as PackException).error) }
        assertFalse(f.exists()); assertFalse(File(f.path + ".part").exists())
    }

    @Test fun plainHttpIsRefusedByDefault() {
        try { ResumableDownloader().download(url, File(dir, "x")); fail() } catch (e: IOException) { assertEquals(PackError.SERVER, (e as PackException).error) }
    }
}
