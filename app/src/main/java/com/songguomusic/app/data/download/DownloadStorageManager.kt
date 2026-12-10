package com.songguomusic.app.data.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
internal class DownloadStorageManager @Inject constructor(@ApplicationContext private val context: Context) {
    private val resolver = context.contentResolver
    private val publication = Mutex()
    private val music = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    fun choose(tree: Uri): DownloadLocation.CustomTree {
        require(DocumentsContract.isTreeUri(tree))
        val root = root(tree)
        val label = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS), null, null, null)?.use {
            check(it.moveToFirst() && it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE != 0) { "目录不可写" }
            it.getString(0)
        } ?: error("无法读取所选目录")
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return DownloadLocation.CustomTree(tree.toString(), label)
    }

    private fun root(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private fun legacyFolder() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "松果SONG")

    /** Opens and closes a read handle without reading the file. Call from an IO thread. */
    fun isUriAccessible(uri: Uri): Boolean = try {
        when (uri.scheme) {
            "file" -> uri.path?.let { path ->
                val file = File(path)
                file.isFile && file.inputStream().use { true }
            } == true
            "content" -> resolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
            else -> false
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    fun entries(location: DownloadLocation): Map<String, Uri> = buildMap {
        when (location) {
            is DownloadLocation.CustomTree -> {
                val tree = Uri.parse(location.treeUri)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val cursor = resolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID),
                    null, null, null) ?: throw IOException("无法读取下载目录")
                cursor.use { while (it.moveToNext()) put(it.getString(0), DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1))) }
            }
            is DownloadLocation.DefaultMediaStore -> if (Build.VERSION.SDK_INT >= 29) {
                val cursor = resolver.query(music, arrayOf("_display_name", "_id"), "relative_path = ?",
                    arrayOf(location.relativePath.trimEnd('/') + "/"), null) ?: throw IOException("无法读取音乐库")
                cursor.use { while (it.moveToNext()) put(it.getString(0), ContentUris.withAppendedId(music, it.getLong(1))) }
            } else {
                val folder = legacyFolder()
                if (folder.exists()) (folder.listFiles() ?: throw IOException("请授权公开音乐目录或选择 SAF 目录")).forEach {
                    put(it.name, Uri.fromFile(it))
                }
            }
        }
    }

    private fun name(uri: Uri): String? = resolver.query(uri, arrayOf("_display_name"), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }

    private fun rename(uri: Uri, label: String, tree: Boolean): Uri {
        if (tree) return DocumentsContract.renameDocument(resolver, uri, label) ?: throw IOException("目录不支持重命名")
        check(resolver.update(uri, ContentValues().apply { put("_display_name", label) }, null, null) == 1)
        return uri
    }

    suspend fun deleteSaved(uri: Uri, stillOwned: () -> Boolean) = publication.withLock {
        if (stillOwned()) delete(uri)
    }

    private fun delete(uri: Uri) {
        when {
            uri.scheme == "file" -> {
                val file = File(requireNotNull(uri.path)).canonicalFile
                require(file.parentFile == legacyFolder().canonicalFile)
                Files.delete(file.toPath())
                scan(file)
            }
            DocumentsContract.isDocumentUri(context, uri) -> check(DocumentsContract.deleteDocument(resolver, uri))
            else -> check(resolver.delete(uri, null, null) == 1)
        }
    }

    private fun scan(file: File) = MediaScannerConnection.scanFile(context, arrayOf(file.path), null, null)

    private fun refreshTreeFile(uri: Uri) {
        resolver.notifyChange(uri, null)
        if (uri.authority != "com.android.externalstorage.documents") return
        val id = DocumentsContract.getDocumentId(uri)
        val volumeId = id.substringBefore(':')
        val relative = id.substringAfter(':', "")
        val root = if (volumeId.equals("primary", true)) Environment.getExternalStorageDirectory()
            else if (Build.VERSION.SDK_INT >= 30) context.getSystemService(android.os.storage.StorageManager::class.java)
                .storageVolumes.firstOrNull { it.uuid.equals(volumeId, true) }?.directory else null
        if (root != null && relative.isNotBlank()) {
            val file = File(root, relative).canonicalFile
            if (file.toPath().startsWith(root.canonicalFile.toPath())) scan(file)
        }
    }

    suspend fun save(location: DownloadLocation, fileName: String, source: File, overwrite: Boolean,
        onPublished: (uri: Uri, replaced: Uri?) -> Unit): Uri? {
        if (Build.VERSION.SDK_INT < 29 && location is DownloadLocation.DefaultMediaStore) {
            val folder = legacyFolder()
            check(folder.isDirectory || folder.mkdirs()) { "请授权公开音乐目录或选择 SAF 目录" }
            val stage = File.createTempFile(".song-", ".tmp", folder)
            try {
                source.copyTo(stage, overwrite = true)
                check(stage.length() == source.length())
                return publication.withLock {
                    val target = File(folder, fileName)
                    if (!overwrite && target.exists()) return@withLock null
                    val replaced = Uri.fromFile(target).takeIf { target.exists() }
                    Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    runCatching { scan(target) }
                    Uri.fromFile(target).also { onPublished(it, replaced) }
                }
            } finally { stage.delete() }
        }

        val tree = location is DownloadLocation.CustomTree
        val suffix = fileName.substringAfterLast('.')
        val mime = when (suffix) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a", "mp4" -> "audio/mp4"
            else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(suffix) ?: "application/octet-stream"
        }
        val nonce = UUID.randomUUID()
        val temporary = "song-stage-$nonce.$suffix"
        var stage: Uri? = when (location) {
            is DownloadLocation.CustomTree -> DocumentsContract.createDocument(resolver, root(Uri.parse(location.treeUri)), mime, temporary)
            is DownloadLocation.DefaultMediaStore -> resolver.insert(music, ContentValues().apply {
                put("_display_name", temporary)
                put("mime_type", mime)
                put("relative_path", location.relativePath.trimEnd('/') + "/")
                put("is_pending", 1)
            })
        }
        try {
            val uri = checkNotNull(stage) { "创建临时文件失败" }
            val expected = java.security.MessageDigest.getInstance("SHA-256")
            val length = resolver.openOutputStream(uri, "w")?.use { dest ->
                source.inputStream().use { java.security.DigestInputStream(it, expected).copyTo(dest) }
            }
            check(length == source.length()) { "目标文件写入不完整" }
            val actual = java.security.MessageDigest.getInstance("SHA-256")
            checkNotNull(resolver.openInputStream(uri)).use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    actual.update(buffer, 0, count)
                }
            }
            check(expected.digest().contentEquals(actual.digest())) { "目标文件校验失败" }
            return publication.withLock {
                val existing = entries(location).entries.firstOrNull { it.key.equals(fileName, ignoreCase = true) }
                if (existing != null && !overwrite) return@withLock null
                if (existing != null && tree) {
                    val type = resolver.getType(existing.value)
                    require(type != Document.MIME_TYPE_DIR && type != null) { "同名项目不是文件" }
                }
                val backup = existing?.let {
                    try {
                        rename(it.value, "song-backup-$nonce.$suffix", tree)
                    } catch (security: SecurityException) {
                        throw IllegalStateException("同名文件由其他应用创建，无法覆盖；请先手动删除或更换目录", security)
                    }
                }
                try {
                    val published = rename(uri, fileName, tree)
                    stage = published
                    check(name(published) == fileName) { "目标目录已存在同名文件" }
                    if (!tree) check(resolver.update(published, ContentValues().apply { put("is_pending", 0) }, null, null) == 1)
                    stage = null
                    if (backup != null) runCatching { delete(backup) }
                    if (tree) runCatching { refreshTreeFile(published) }
                    onPublished(published, existing?.value)
                    published
                } catch (failure: Exception) {
                    stage?.let { delete(it) }
                    stage = null
                    if (backup != null) rename(backup, existing.key, tree)
                    throw failure
                }
            }
        } finally { stage?.let { runCatching { delete(it) } } }
    }
}
