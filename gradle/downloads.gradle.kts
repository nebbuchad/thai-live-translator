// Fetches the two large files that are not kept in this project:
// the sherpa-onnx library and the Thai speech model. Both come from the
// official GitHub releases of k2-fsa/sherpa-onnx. The properties exist so the
// tasks can be tried with local files.
import java.net.URI

val sherpaUrl = (findProperty("sherpaUrl") as String?)
    ?: "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar"
val thaiModel = "sherpa-onnx-zipformer-thai-2024-06-20"
val thaiUrl = (findProperty("thaiUrl") as String?)
    ?: "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$thaiModel.tar.bz2"

fun fetch(url: String, target: File) {
    if (target.exists()) return
    target.parentFile.mkdirs()
    val part = File(target.path + ".part")
    println("Downloading $url")
    URI(url).toURL().openStream().use { input -> part.outputStream().use { input.copyTo(it) } }
    check(part.length() > 0 && part.renameTo(target)) { "Download failed: $url" }
}

val downloads = layout.projectDirectory.dir("downloads").asFile
val sherpaAar = File(downloads, "sherpa-onnx-2.0.4.aar")
val thaiAssets = File(downloads, "assets")

val downloadSherpa = tasks.register("downloadSherpa") {
    outputs.file(sherpaAar)
    doLast { fetch(sherpaUrl, sherpaAar) }
}

val downloadThaiModel = tasks.register("downloadThaiModel") {
    outputs.dir(thaiAssets)
    doLast {
        val dir = File(thaiAssets, "thai")
        val names = mapOf(
            "encoder-epoch-12-avg-5.int8.onnx" to "encoder.onnx",
            "decoder-epoch-12-avg-5.onnx" to "decoder.onnx",
            "joiner-epoch-12-avg-5.int8.onnx" to "joiner.onnx",
            "tokens.txt" to "tokens.txt",
        )
        if (names.values.any { !File(dir, it).exists() }) {
            val archive = File(downloads, "$thaiModel.tar.bz2")
            fetch(thaiUrl, archive)
            copy {
                from(tarTree(resources.bzip2(archive))) {
                    // Only these four files are taken out of the archive, without its folders.
                    include(names.keys.map { "$thaiModel/$it" })
                    eachFile { path = names.getValue(name) }
                    includeEmptyDirs = false
                }
                into(dir)
            }
            val missing = names.values.filter { !File(dir, it).exists() }
            check(missing.isEmpty()) { "Thai model archive lacks $missing" }
            archive.delete()
        }
    }
}

project.extra["sherpaAar"] = sherpaAar
project.extra["thaiAssets"] = thaiAssets
