package com.songguomusic.app.data.download

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val LEGACY_STORAGE_PERMISSION_MESSAGE =
    "Android 8–9 请先授权存储权限，或在下载设置中选择自定义目录"

internal interface DownloadStorage {
    fun choose(tree: Uri): DownloadLocation.CustomTree
    fun isUriAccessible(uri: Uri): Boolean
    fun entries(location: DownloadLocation): Map<String, Uri>
    fun releaseUnusedTreePermissions(activeTreeUri: String?, referencedTreeUris: Set<String>)
    suspend fun deleteSaved(uri: Uri, stillOwned: () -> Boolean)
    suspend fun save(location: DownloadLocation, fileName: String, source: File, overwrite: Boolean,
        onPublished: (uri: Uri, replaced: Uri?) -> Unit): Uri?
}

internal fun unusedDownloadTrees(
    persisted: Set<String>,
    activeTreeUri: String?,
    referencedTreeUris: Set<String>,
): Set<String> = persisted - referencedTreeUris - setOfNotNull(activeTreeUri)

@Singleton
internal class DownloadStorageManager @Inject constructor(@ApplicationContext private val context: Context) : DownloadStorage {
    private val resolver = context.contentResolver
    private val publication = Mutex()
    private val music = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    override fun choose(tree: Uri): DownloadLocation.CustomTree {
        require(DocumentsContract.isTreeUri(tree))
        val root = root(tree)
        val label = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_FLAGS), null, null, null)?.use {
            check(it.moveToFirst() && it.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE != 0) { "目录不可写" }
            it.getString(0)
        } ?: error("无法读取所选目录")
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return DownloadLocation.CustomTree(tree.toString(), label)
    }

    override fun releaseUnusedTreePermissions(activeTreeUri: String?, referencedTreeUris: Set<String>) {
        val trees = resolver.persistedUriPermissions.filter { DocumentsContract.isTreeUri(it.uri) }
            .associateBy { it.uri.toString() }
        unusedDownloadTrees(trees.keys, activeTreeUri, referencedTreeUris).forEach { tree ->
            val permission = trees.getValue(tree)
            val read = if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
            val write = if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
            // A provider or the user may already have revoked the grant.
            runCatching { resolver.releasePersistableUriPermission(permission.uri, read or write) }
        }
    }

    private fun root(tree: Uri) = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private fun legacyFolder() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "松果SONG")

    /** Opens and closes a read handle without reading the file. Call from an IO thread. */
    override fun isUriAccessible(uri: Uri): Boolean = try {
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

    override fun entries(location: DownloadLocation): Map<String, Uri> = buildMap {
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

    override suspend fun deleteSaved(uri: Uri, stillOwned: () -> Boolean) = publication.withLock {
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

    override suspend fun save(location: DownloadLocation, fileName: String, source: File, overwrite: Boolean,
        onPublished: (uri: Uri, replaced: Uri?) -> Unit): Uri? {
        currentCoroutineContext().ensureActive()
        if (Build.VERSION.SDK_INT < 29 && location is DownloadLocation.DefaultMediaStore) {
            if (context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException(LEGACY_STORAGE_PERMISSION_MESSAGE)
            }
            val folder = legacyFolder()
            check(folder.isDirectory || folder.mkdirs()) { "请授权公开音乐目录或选择 SAF 目录" }
            val stage = File.createTempFile(".song-", ".tmp", folder)
            try {
                copyAndVerify(source, stage::outputStream, stage::inputStream)
                val target = File(folder, fileName)
                val saved = publication.withLock {
                    currentCoroutineContext().ensureActive()
                    if (!overwrite && target.exists()) return@withLock null
                    val replaced = Uri.fromFile(target).takeIf { target.exists() }
                    withContext(NonCancellable) {
                        Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        Uri.fromFile(target).also { onPublished(it, replaced) }
                    }
                }
                if (saved != null) runCatching { scan(target) }
                return saved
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
            copyAndVerify(source, { checkNotNull(resolver.openOutputStream(uri, "w")) },
                { checkNotNull(resolver.openInputStream(uri)) })
            val saved = publication.withLock {
                val existing = entries(location).entries.firstOrNull { it.key.equals(fileName, ignoreCase = true) }
                if (existing != null && !overwrite) return@withLock null
                if (existing != null && tree) {
                    val type = resolver.getType(existing.value)
                    require(type != Document.MIME_TYPE_DIR && type != null) { "同名项目不是文件" }
                }
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val backup = existing?.let {
                        try {
                            rename(it.value, "song-backup-$nonce.$suffix", tree)
                        } catch (security: SecurityException) {
                            throw IllegalStateException("同名文件由其他应用创建，无法覆盖；请先手动删除或更换目录", security)
                        }
                    }
                    val published = try {
                        rename(uri, fileName, tree).also { renamed ->
                            stage = renamed
                            check(name(renamed) == fileName) { "目标目录已存在同名文件" }
                            if (!tree) check(resolver.update(renamed, ContentValues().apply { put("is_pending", 0) }, null, null) == 1)
                        }
                    } catch (failure: Exception) {
                        runCatching {
                            stage?.let { delete(it) }
                            stage = null
                        }.exceptionOrNull()?.let(failure::addSuppressed)
                        if (backup != null) runCatching { rename(backup, existing.key, tree) }
                            .exceptionOrNull()?.let(failure::addSuppressed)
                        throw failure
                    }
                    stage = null
                    if (backup != null) runCatching { delete(backup) }
                    onPublished(published, existing?.value)
                    published
                }
            }
            if (tree && saved != null) runCatching { refreshTreeFile(saved) }
            return saved
        } finally { stage?.let { runCatching { delete(it) } } }
    }

    private suspend fun copyAndVerify(source: File, openOutput: () -> OutputStream, openInput: () -> InputStream) {
        val expected = MessageDigest.getInstance("SHA-256")
        val length = openOutput().use { output ->
            DigestInputStream(source.inputStream(), expected).use { input ->
                input.readChunks { buffer, count -> output.write(buffer, 0, count) }
            }
        }
        check(length == source.length()) { "目标文件写入不完整" }
        val actual = MessageDigest.getInstance("SHA-256")
        openInput().use { input -> input.readChunks { buffer, count -> actual.update(buffer, 0, count) } }
        check(expected.digest().contentEquals(actual.digest())) { "目标文件校验失败" }
    }

    private suspend fun InputStream.readChunks(consume: (ByteArray, Int) -> Unit): Long {
        val context = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        var length = 0L
        while (true) {
            context.ensureActive()
            val count = read(buffer)
            context.ensureActive()
            if (count < 0) return length
            consume(buffer, count)
            length += count
        }
    }
}
