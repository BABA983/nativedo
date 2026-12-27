package io.github.baba983.nativedo.settings

import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.AutoDeleteMediaTask
import org.telegram.messenger.FileLoader
import org.telegram.messenger.ImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The three groups the storage screen draws; bytes, not formatted yet. */
data class StorageSizes(
    val imagesAndVideos: Long,
    val documents: Long,
    val otherCache: Long,
) {
    val total: Long
        get() = imagesAndVideos + documents + otherCache
}

/**
 * Measures and clears the caches this client fills: the directories upstream's image and file
 * pipeline reads (avatars, post images, emoji and attachments all land in them), reached through
 * [FileLoader] so the screen and the loaders agree on where files are.
 *
 * <p>What is never touched is everything outside those directories - the session store, the
 * cookie jar and the WebView's own data do not live under them, and clearing a cache is not
 * signing out. The cleanup removes files but leaves directories and `drafts` alone (upstream's
 * `CacheControlActivity.cleanDirJava` skips it). The app's own scratch directories - picked
 * uploads, recordings, update packages - are counted as other cache, and clearing drops what in
 * them is more than an hour old.</p>
 */
object StorageLoader {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    const val IMAGES = 1
    const val DOCUMENTS = 2
    const val OTHER = 4
    const val ALL = IMAGES or DOCUMENTS or OTHER

    // Resolve ownership before filtering by selection. Shared fallback paths belong to Other;
    // nested roots are always visited separately, never through their parent group.
    internal fun visitMedia(selected: Int, visit: (Int, File) -> Unit) {
        val roots = mutableMapOf<File, Int>()
        val scratch = tempDirs(ApplicationLoader.applicationContext.cacheDir)
        fun register(group: Int, vararg types: Int) {
            for (type in types) {
                val dir = FileLoader.checkDirectory(type)?.absoluteFile?.normalize() ?: continue
                if (scratch.any { dir.startsWith(it) } || dir.path.split(File.separator).contains("drafts")) continue
                val owner = roots[dir]
                roots[dir] = if (owner == null || owner == group) group else OTHER
            }
        }
        register(IMAGES, FileLoader.MEDIA_DIR_IMAGE, FileLoader.MEDIA_DIR_IMAGE_PUBLIC,
            FileLoader.MEDIA_DIR_VIDEO, FileLoader.MEDIA_DIR_VIDEO_PUBLIC)
        register(DOCUMENTS, FileLoader.MEDIA_DIR_DOCUMENT, FileLoader.MEDIA_DIR_FILES)
        register(OTHER, FileLoader.MEDIA_DIR_CACHE, FileLoader.MEDIA_DIR_AUDIO, FileLoader.MEDIA_DIR_STORIES)
        val excluded = roots.keys + scratch
        for ((dir, group) in roots) {
            if (selected and group != 0) walk(dir, excluded) { visit(group, it) }
        }
    }

    private fun safeEntry(file: File): Boolean {
        if (file.name == "drafts" || file.name == ".nomedia" || file.absolutePath in AutoDeleteMediaTask.usingFilePaths) return false
        // Android can canonicalize the app's /data/user/0 to /data/data. Trust only the
        // system cache root, never a symlink below it. Keep the original path for file locks.
        return runCatching {
            val cache = ApplicationLoader.applicationContext.cacheDir
            val expected = if (file.startsWith(cache)) cache.canonicalFile.resolve(file.relativeTo(cache)) else file.absoluteFile
            file.canonicalFile == expected
        }.getOrDefault(false)
    }

    private fun walk(file: File, excluded: Set<File>, visit: (File) -> Unit) {
        if (!safeEntry(file)) return
        if (file.isFile) {
            visit(file)
            return
        }
        for (child in file.listFiles().orEmpty()) {
            if (child !in excluded) walk(child, excluded, visit)
        }
    }

    internal fun visitTemp(cacheDir: File, cutoff: Long, visit: (File) -> Unit) {
        for (dir in tempDirs(cacheDir)) {
            walk(dir, emptySet()) { if (it.lastModified() < cutoff) visit(it) }
        }
    }

    /** Measures the three groups off the UI thread and answers on the calling (main) thread. */
    fun sizes(onDone: (StorageSizes) -> Unit) {
        scope.launch {
            val sizes = withContext(Dispatchers.IO) {
                val bytes = mutableMapOf<Int, Long>()
                visitMedia(ALL) { group, file -> bytes[group] = (bytes[group] ?: 0L) + file.length() }
                var temp = 0L
                visitTemp(ApplicationLoader.applicationContext.cacheDir, System.currentTimeMillis() - HOUR_MS) {
                    temp += it.length()
                }
                StorageSizes(bytes[IMAGES] ?: 0L, bytes[DOCUMENTS] ?: 0L, (bytes[OTHER] ?: 0L) + temp)
            }
            onDone(sizes)
        }
    }

    /**
     * Deletes the cached files and answers with the bytes freed. Directories are kept; the
     * `drafts` directory is skipped the way upstream's cleaner skips it; after the files are
     * gone the in-memory image cache is dropped too, so a row cannot keep drawing a file the
     * reader just cleared.
     */
    fun clear(selected: Int = ALL, onDone: (Long) -> Unit) {
        scope.launch {
            val freed = withContext(Dispatchers.IO) {
                var bytes = 0L
                visitMedia(selected) { _, file -> bytes += StorageJanitor.clearUnused(file) }
                if (selected and OTHER != 0) {
                    bytes += StorageJanitor.sweepTemp(ApplicationLoader.applicationContext, System.currentTimeMillis() - HOUR_MS)
                }
                bytes
            }
            if (selected and (IMAGES or OTHER) != 0) runCatching { ImageLoader.getInstance().clearMemory() }
            onDone(freed)
        }
    }

    /** The app's own scratch directories under its private cache, which upstream's loader does not name. */
    private fun tempDirs(cacheDir: File): List<File> = StorageJanitor.TEMP_DIRS.map { File(cacheDir, it) }

    private const val HOUR_MS = 60L * 60 * 1000
}
