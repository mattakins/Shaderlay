package com.shaderlay.app.shaders

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

enum class Source(val label: String) { Bundled("Included"), Full("Full library"), Imported("Imported") }

data class Preset(
    val path: String,
    val name: String,
    /** Folder path inside its library, e.g. "crt" or "handheld/console-border". */
    val category: String,
    val source: Source,
)

/** The full library download, shared by setup and the Library page. */
sealed interface FullDownload {
    data object Idle : FullDownload

    /** [total] is the server's size, or an estimate when it sends none ([estimated]). */
    data class Running(
        val read: Long,
        val total: Long,
        val estimated: Boolean,
        /** Presets unpacked so far; the archive unpacks as it arrives. */
        val presets: Int = 0,
    ) : FullDownload {
        /** 0..1; an estimate never shows as finished before it is. */
        val fraction: Float get() = (read.toFloat() / total).coerceIn(0f, if (estimated) 0.98f else 1f)
    }

    data class Failed(val error: String) : FullDownload
}

/** Finds presets on disk, and installs the bundled set, the full library, and imported folders. */
class ShaderLibrary(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _download = MutableStateFlow<FullDownload>(FullDownload.Idle)
    val download: StateFlow<FullDownload> = _download.asStateFlow()
    private val root = File(context.filesDir, "shaders")
    private val bundledDir = File(root, "bundled")
    private val fullDir = File(root, "full")
    private val importedDir = File(root, "imported")

    private val _presets = MutableStateFlow<List<Preset>>(emptyList())
    val presets: StateFlow<List<Preset>> = _presets.asStateFlow()

    val hasFullLibrary: Boolean get() = File(fullDir, MARKER).exists()

    suspend fun prepare() = withContext(Dispatchers.IO) {
        installBundled()
        rescan()
    }

    private fun installBundled() {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val stamp = "${info.longVersionCode}-${info.lastUpdateTime}"
        val marker = File(bundledDir, MARKER)
        if (marker.exists() && marker.readText() == stamp) return
        bundledDir.deleteRecursively()
        copyAssets("shaders", bundledDir)
        marker.writeText(stamp)
        Log.i(TAG, "installed bundled shaders")
    }

    private fun copyAssets(path: String, dest: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            context.assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            return
        }
        dest.mkdirs()
        children.forEach { copyAssets("$path/$it", File(dest, it)) }
    }

    fun rescan() {
        val list = mutableListOf<Preset>()
        fun scan(dir: File, source: Source) {
            if (!dir.exists()) return
            dir.walkTopDown()
                .onEnter { it.name != "test" && it.name != "spec" && !it.name.startsWith(".") }
                .filter { it.isFile && it.extension == "slangp" }
                .forEach { f ->
                    val rel = f.parentFile!!.relativeTo(dir).path
                    list += Preset(f.absolutePath, f.nameWithoutExtension, rel.ifEmpty { "." }, source)
                }
        }
        scan(bundledDir, Source.Bundled)
        File(fullDir, "slang-shaders").let { scan(it, Source.Full) }
        importedDir.listFiles()?.forEach { scan(it, Source.Imported) }
        _presets.value = list.sortedWith(compareBy({ it.source }, { it.category }, { it.name }))
    }

    /**
     * Download the full library in the background, unless a download is already running. It
     * outlives the screen that started it; watch [download]. Calls [done] with an error or null.
     */
    fun startFullDownload(done: (String?) -> Unit = {}) {
        if (_download.value is FullDownload.Running) return
        _download.value = FullDownload.Running(0, ESTIMATED_BYTES, estimated = true)
        scope.launch {
            var shown = 0L
            var found = 0
            val err = downloadFull(onPreset = { found++ }) { read, total ->
                // Every read is a few KB; the bar only needs a step every quarter megabyte.
                if (read - shown >= 256_000) {
                    shown = read
                    val known = total > 0
                    _download.value = FullDownload.Running(read, if (known) total else maxOf(ESTIMATED_BYTES, read), !known, found)
                }
            }
            _download.value = if (err == null) FullDownload.Idle else FullDownload.Failed(err)
            done(err)
        }
    }

    /** Download the full libretro slang-shaders library. [progress] gets bytes downloaded. */
    suspend fun downloadFull(
        url: String = REPO_ZIP,
        /** Called for each preset unpacked. */
        onPreset: () -> Unit = {},
        progress: (Long, Long) -> Unit,
    ): String? = withContext(Dispatchers.IO) {
        val tmp = File(root, "full.tmp")
        tmp.deleteRecursively()
        tmp.mkdirs()
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            if (conn.responseCode != 200) return@withContext "Download failed (HTTP ${conn.responseCode})"
            val total = conn.contentLengthLong
            var read = 0L
            val counting = object : java.io.FilterInputStream(conn.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) { read += it; progress(read, total) } }
            }
            ZipInputStream(counting.buffered()).use { zip ->
                val base = tmp.canonicalPath
                while (true) {
                    val e = zip.nextEntry ?: break
                    // Strip the top-level "slang-shaders-master/" folder.
                    val name = e.name.substringAfter('/', "")
                    if (name.isEmpty()) continue
                    val out = File(tmp, "slang-shaders/$name")
                    if (!out.canonicalPath.startsWith(base + File.separator)) continue
                    if (e.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                        if (out.extension == "slangp") onPreset()
                    }
                }
            }
            File(tmp, MARKER).writeText(url)
            fullDir.deleteRecursively()
            if (!tmp.renameTo(fullDir)) return@withContext "Couldn't install the library"
            rescan()
            null
        } catch (e: java.net.UnknownHostException) {
            Log.e(TAG, "download", e)
            "No internet connection. Connect to Wi-Fi, then retry."
        } catch (e: Exception) {
            Log.e(TAG, "download", e)
            "Download failed: ${e.message}"
        } finally {
            tmp.deleteRecursively()
        }
    }

    suspend fun removeFull() = withContext(Dispatchers.IO) {
        fullDir.deleteRecursively()
        rescan()
    }

    /** Copy a user-picked folder (e.g. RetroArch's shaders folder) into app storage. */
    suspend fun importFolder(tree: Uri): String? = withContext(Dispatchers.IO) {
        val doc = DocumentFile.fromTreeUri(context, tree) ?: return@withContext "Couldn't open that folder"
        val name = safeName(doc.name ?: "folder") ?: "folder"
        val dest = File(importedDir, name)
        importedDir.mkdirs()
        val base = dest.canonicalPath + File.separator
        dest.deleteRecursively()
        var count = 0
        var total = 0L
        fun copy(d: DocumentFile, to: File, depth: Int) {
            if (depth > MAX_DEPTH) return
            to.mkdirs()
            d.listFiles().forEach { c ->
                // Names come from the storage provider; never let one leave the folder.
                val n = safeName(c.name ?: return@forEach) ?: return@forEach
                val target = File(to, n)
                if (!target.canonicalPath.startsWith(base)) return@forEach
                if (c.isDirectory) {
                    copy(c, target, depth + 1)
                } else if (target.extension.lowercase() in SHADER_FILES) {
                    total += c.length()
                    if (total > MAX_IMPORT_BYTES) throw IllegalStateException("folder is over ${MAX_IMPORT_BYTES / 1_000_000} MB of shader files")
                    context.contentResolver.openInputStream(c.uri)?.use { input ->
                        target.outputStream().use { input.copyTo(it) }
                        count++
                    }
                }
            }
        }
        try {
            copy(doc, dest, 0)
        } catch (e: Exception) {
            dest.deleteRecursively()
            return@withContext "Import failed: ${e.message}"
        }
        rescan()
        if (presets.value.none { it.source == Source.Imported && it.path.startsWith(dest.path) }) {
            "No .slangp presets found in $name ($count files copied)"
        } else null
    }

    suspend fun removeImported(name: String) = withContext(Dispatchers.IO) {
        safeName(name)?.let { File(importedDir, it).deleteRecursively() }
        rescan()
    }

    /** A single path segment that can't escape its folder, or null. */
    private fun safeName(raw: String): String? {
        val n = raw.replace(Regex("[^A-Za-z0-9._ ()+-]"), "_").trim()
        return n.takeUnless { it.isEmpty() || it == "." || it == ".." }
    }

    fun importedFolders(): List<String> = importedDir.listFiles()?.map { it.name }?.sorted().orEmpty()

    companion object {
        private const val TAG = "ShaderLibrary"
        private const val MARKER = ".installed"
        private const val MAX_DEPTH = 12
        private const val MAX_IMPORT_BYTES = 300_000_000L

        /** Files a slang preset can reference: presets, shader sources, includes, LUT images. */
        private val SHADER_FILES = setOf("slangp", "slang", "inc", "h", "glsl", "png", "jpg", "jpeg", "bmp", "tga")
        /** GitHub sends the archive without a length; it was 54.7 MB in December 2026. */
        private const val ESTIMATED_BYTES = 55_000_000L
        const val REPO_ZIP ="https://github.com/libretro/slang-shaders/archive/refs/heads/master.zip"
    }
}
