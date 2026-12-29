package de.thailive.translator.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import de.thailive.translator.R
import de.thailive.translator.core.BetterModel
import de.thailive.translator.core.InstallProgress
import de.thailive.translator.core.InstallSummary
import de.thailive.translator.core.Languages
import de.thailive.translator.core.Pack
import de.thailive.translator.core.PackError
import de.thailive.translator.core.PackException
import de.thailive.translator.core.PackInstaller
import de.thailive.translator.core.ResumableDownloader
import de.thailive.translator.core.SpeechModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit

fun speechModelDir(context: Context, model: SpeechModel) = File(context.filesDir, "whisper-${model.id}")
fun betterModelFile(context: Context) = File(context.filesDir, "better/model.gguf")

/** Large files over HTTP. Stops when Wi-Fi was wanted and is gone. */
private abstract class FilePack(private val context: Context, private val wifiOnly: Boolean) : Pack {
    protected fun fetch(url: String, target: File, progress: (Float) -> Unit, cancelled: () -> Boolean) {
        var nextCheck = 0L
        ResumableDownloader().download(url, target, { got, total ->
            val now = System.nanoTime()
            if (now > nextCheck) {
                nextCheck = now + 1_000_000_000L
                if (wifiOnly && currentNetwork(context) != Network.WIFI) throw PackException(PackError.OFFLINE, "Wi-Fi lost")
                progress(if (total > 0) got.toFloat() / total else 0f)
            }
        }, cancelled)
    }
}

private class SpeechPack(private val context: Context, private val model: SpeechModel, wifiOnly: Boolean) :
    FilePack(context, wifiOnly) {
    override val label: String = context.getString(R.string.pack_speech)
    override val estimatedBytes = model.estimatedBytes
    override fun isInstalled() = model.files.all { File(speechModelDir(context, model), it).exists() }

    override fun install(progress: (Float) -> Unit, cancelled: () -> Boolean) {
        for ((index, file) in model.files.withIndex()) {
            fetch(model.url(file), File(speechModelDir(context, model), file), { progress((index + it) / model.files.size) }, cancelled)
        }
    }
}

private class BetterPack(private val context: Context, wifiOnly: Boolean) : FilePack(context, wifiOnly) {
    override val label: String = context.getString(R.string.pack_better)
    override val estimatedBytes = BetterModel.ESTIMATED_BYTES
    override fun isInstalled() = betterModelFile(context).exists()

    override fun install(progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val c = URL(BetterModel.FILE_LIST_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        val list = try {
            when (c.responseCode) {
                200 -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                401, 403 -> throw PackException(PackError.LOGIN_REQUIRED, "file list")
                else -> throw PackException(PackError.SERVER, "file list HTTP ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
        val file = BetterModel.choose(BetterModel.parseFileList(list)) ?: throw PackException(PackError.SERVER, "no suitable file")
        fetch(BetterModel.url(file.path), betterModelFile(context), progress, cancelled)
    }
}

/** One ML Kit language. ML Kit does not report bytes, only finished or failed. */
private class TranslationPack(context: Context, code: String, private val wifiOnly: Boolean, ui: Locale) : Pack {
    override val label: String = context.getString(R.string.pack_language, Languages.name(code, ui))
    override val estimatedBytes = 30_000_000L // "around 30MB" in the ML Kit documentation
    private val model = TranslateRemoteModel.Builder(code).build()
    private val manager = RemoteModelManager.getInstance()

    override fun isInstalled(): Boolean = try {
        Tasks.await(manager.isModelDownloaded(model), 20, TimeUnit.SECONDS)
    } catch (e: Exception) {
        false
    }

    override fun install(progress: (Float) -> Unit, cancelled: () -> Boolean) {
        val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        val task = manager.download(model, conditions)
        val end = System.nanoTime() + TimeUnit.MINUTES.toNanos(5)
        while (!task.isComplete) {
            if (cancelled()) throw PackException(PackError.CANCELLED)
            if (System.nanoTime() > end) throw PackException(PackError.OFFLINE, "ML Kit does not answer")
            Thread.sleep(200)
        }
        Tasks.await(task)
    }
}

/** Runs the download outside of any screen, so changing the screen does not stop it. */
object PackDownloads {
    interface Observer {
        fun onProgress(progress: InstallProgress)
        fun onFinished(summary: InstallSummary)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancel = false
    @Volatile var running = false
        private set
    var observer: Observer? = null
    var last: InstallProgress? = null
        private set

    /** In the order of importance: a conversation Thai - German is possible after the first four. */
    fun packs(context: Context, settings: Settings, wifiOnly: Boolean): List<Pack> {
        val ui = Locale.forLanguageTag(settings.uiLanguage)
        val first = listOf(Languages.THAI, "en", Languages.DEFAULT_PARTNER)
        val all = TranslateLanguage.getAllLanguages()
        val ordered = first.filter { it in all } + all.filter { it !in first }.sorted()
        val list = ArrayList<Pack>()
        list.add(SpeechPack(context, settings.model, wifiOnly))
        ordered.mapTo(list) { TranslationPack(context, it, wifiOnly, ui) }
        if (settings.better) list.add(ESSENTIAL, BetterPack(context, wifiOnly))
        return list
    }

    /** Blocks for a moment; not on the main thread. */
    fun essentialsInstalled(context: Context, settings: Settings): Boolean =
        packs(context, settings, true).take(ESSENTIAL).all { it.isInstalled() }

    /** Result of the last run, null while running or before the first. */
    var summary: InstallSummary? = null
        private set

    /** Voices follow on their own once all packs are there. Main thread only. */
    fun start(context: Context, packs: List<Pack>, wifiOnly: Boolean) {
        if (running) return
        val app = context.applicationContext
        running = true
        summary = null
        cancel = false
        last = null
        Thread({
            val result = PackInstaller().run(packs, { cancel }) { p -> main.post { last = p; observer?.onProgress(p) } }
            main.post {
                running = false
                summary = result
                if (result.complete) VoiceLoader.get(app).load(allowMetered = !wifiOnly)
                observer?.onFinished(result)
            }
        }, "downloads").start()
        DownloadService.start(app)
    }

    fun cancel() { cancel = true }

    private const val ESSENTIAL = 4
}

enum class Network { WIFI, METERED, NONE }

fun currentNetwork(context: Context): Network {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
    return when {
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> Network.NONE
        !cm.isActiveNetworkMetered -> Network.WIFI
        else -> Network.METERED
    }
}
