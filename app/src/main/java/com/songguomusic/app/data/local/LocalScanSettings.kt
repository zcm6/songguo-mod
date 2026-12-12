package com.songguomusic.app.data.local

import com.songguomusic.app.data.model.Song
import java.util.Locale

internal data class LocalScanSettings(
    val minDurationMs: Long = 20_000L,
    val minSizeBytes: Long = 0L,
    val excludedFolders: Set<LocalScanFolder> = emptySet(),
) {
    fun withFolderExcluded(folder: LocalScanFolder, exclude: Boolean): LocalScanSettings =
        copy(excludedFolders = if (exclude) excludedFolders + folder else excludedFolders - folder)

    companion object {
        val durationOptionsMs = listOf(0L, 20_000L, 60_000L)
        val sizeOptionsBytes = listOf(0L, 512L * 1024, 1024L * 1024)
    }
}

/** path 始终按 Android 路径分段，保留文件夹名称的大小写、空格及反斜杠。 */
@ConsistentCopyVisibility
internal data class LocalScanFolder private constructor(val volume: String, val path: String) {
    val storageKey: String get() = "$volume/$path"
    val displayPath: String get() = when (volume) {
        "" -> "/$path"
        PRIMARY -> "主存储 /$path"
        else -> "存储卷 $volume /$path"
    }

    private val parent: LocalScanFolder? get() = when {
        path.isEmpty() -> null
        '/' in path -> LocalScanFolder(volume, path.substringBeforeLast('/'))
        volume.isNotEmpty() -> LocalScanFolder(volume, "")
        else -> null
    }

    fun isExcludedBy(excluded: Set<LocalScanFolder>): Boolean {
        if (excluded.isEmpty()) return false
        var folder: LocalScanFolder? = this
        while (folder != null) {
            if (folder in excluded) return true
            folder = folder.parent
        }
        return false
    }

    companion object {
        private const val PRIMARY = "external_primary"

        private fun volumeKey(name: String?): String? = name?.lowercase(Locale.ROOT)?.takeIf {
            it.isNotBlank() && '/' !in it && '\u0000' !in it && it !in setOf(".", "..", "external", "internal")
        }

        private fun segments(path: String): List<String>? {
            if ('\u0000' in path) return null
            val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
            return parts.takeUnless { ".." in it }
        }

        fun fromStorageKey(key: String): LocalScanFolder? {
            if ('/' !in key) return null
            val volume = key.substringBefore('/')
            val path = key.substringAfter('/')
            if (volume.isEmpty() && path.isEmpty() || volume.isNotEmpty() && volumeKey(volume) != volume) return null
            // 不用损坏的偏好构造更宽的排除范围。只有扫描器写出的标准形式可以回读。
            if (segments(path)?.joinToString("/") != path) return null
            return LocalScanFolder(volume, path)
        }

        fun fromMediaStore(volumeName: String?, relativePath: String?, filePath: String?, primaryRoot: String?): LocalScanFolder? {
            val volume = volumeKey(volumeName)
            if (volume != null && relativePath != null && (relativePath == "/" || !relativePath.startsWith('/'))) {
                segments(relativePath)?.let { return LocalScanFolder(volume, it.joinToString("/")) }
            }
            if (filePath == null || !filePath.startsWith('/') || filePath.endsWith('/')) return null
            val parts = segments(filePath) ?: return null
            val directory = parts.dropLast(1)
            if (directory.isEmpty()) return null
            val absolute = "/" + directory.joinToString("/")
            val root = primaryRoot?.trimEnd('/')?.takeIf(String::isNotEmpty)
            if (root != null && (absolute == root || absolute.startsWith("$root/"))) {
                return LocalScanFolder(PRIMARY, absolute.removePrefix(root).removePrefix("/"))
            }
            val first = directory.first()
            val second = directory.getOrNull(1)
            val third = directory.getOrNull(2)
            val (legacyVolume, prefixLength) = when {
                first == "sdcard" -> PRIMARY to 1
                first == "mnt" && second == "sdcard" -> PRIMARY to 2
                first == "storage" && second == "self" && third == "primary" -> PRIMARY to 3
                first == "storage" && second != null && second != "emulated" && second != "self" -> second to 2
                first == "mnt" && second == "media_rw" && third != null -> third to 3
                else -> return LocalScanFolder("", absolute.drop(1))
            }
            return LocalScanFolder(volumeKey(legacyVolume) ?: return null, directory.drop(prefixLength).joinToString("/"))
        }

        fun choices(directories: Set<LocalScanFolder>): List<LocalScanFolder> = buildSet {
            for (directory in directories) {
                add(directory)
                // 未知挂载点沿用真实绝对目录，避免给出跨存储卷的 /mnt 或 /storage 选项。
                if (directory.volume.isEmpty()) continue
                var parent = directory.parent
                while (parent != null && parent.path.isNotEmpty()) {
                    add(parent)
                    parent = parent.parent
                }
            }
        }.sortedBy(LocalScanFolder::storageKey)
    }
}

internal data class LocalAudioEntry(val song: Song, val sizeBytes: Long?, val folder: LocalScanFolder?)

/** 一个 MediaStore 快照同时供设置选目录、浏览及旧会话查 ID。 */
internal class LocalAudioCatalog(private val entries: List<LocalAudioEntry>) {
    val playbackSongs: List<Song> by lazy { entries.map(LocalAudioEntry::song) }
    val folders: List<LocalScanFolder> by lazy {
        LocalScanFolder.choices(entries.mapNotNullTo(mutableSetOf(), LocalAudioEntry::folder))
    }

    private var lastSettings: LocalScanSettings? = null
    private var lastSongs: List<Song> = emptyList()

    @Synchronized
    fun visibleSongs(settings: LocalScanSettings): List<Song> {
        if (settings == lastSettings) return lastSongs
        val excluded = settings.excludedFolders
        val folderDecisions = mutableMapOf<LocalScanFolder, Boolean>()
        val songs = if (settings.minDurationMs == 0L && settings.minSizeBytes == 0L && excluded.isEmpty()) {
            playbackSongs
        } else buildList {
            for ((song, size, folder) in entries) {
                if (song.durationMs < settings.minDurationMs) continue
                if (settings.minSizeBytes > 0 && (size == null || size < settings.minSizeBytes)) continue
                if (folder != null && excluded.isNotEmpty() && folderDecisions.getOrPut(folder) { folder.isExcludedBy(excluded) }) continue
                add(song)
            }
        }
        lastSettings = settings
        lastSongs = songs
        return songs
    }
}
