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
import java.nio.file.AtomicMoveNotSupportedException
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

internal const val LEGACY_STORAGE_PERMISSION_MESSAGE =
    "Android 8–9 请先授权存储权限，或在下载设置中选择自定义目录"

internal interface DownloadStorage {
    fun choose(tree: Uri): DownloadLocation.CustomTree
    fun isUriAccessible(uri: Uri): Boolean
    fun entries(location: DownloadLocation): Map<String, Uri>
    fun releaseUnusedTreePermissions(activeTreeUri: String?, referencedTreeUris: Set<String>)
    suspend fun recoverPendingOverwrites() {}
    suspend fun deleteSaved(uri: Uri, stillOwned: () -> Boolean)
    suspend fun save(location: DownloadLocation, fileName: String, source: File, overwrite: Boolean,
        beforePublish: suspend () -> Unit,
        onPublished: (uri: String, replaced: String?) -> Unit): String?
}

@Serializable
internal data class OverwriteJournalLocation(
    val isTree: Boolean,
    val treeUri: String? = null,
    val label: String = "",
    val relativePath: String = "Music/松果SONG",
) {
    fun toDownloadLocation(): DownloadLocation = if (isTree) {
        DownloadLocation.CustomTree(requireNotNull(treeUri), label)
    } else {
        DownloadLocation.DefaultMediaStore(relativePath)
    }

    companion object {
        fun from(location: DownloadLocation): OverwriteJournalLocation = when (location) {
            is DownloadLocation.CustomTree -> OverwriteJournalLocation(
                isTree = true,
                treeUri = location.treeUri,
                label = location.label,
            )
            is DownloadLocation.DefaultMediaStore -> OverwriteJournalLocation(
                isTree = false,
                relativePath = location.relativePath,
            )
        }
    }
}

@Serializable
internal data class OverwriteJournalEntry(
    val id: String,
    val targetName: String,
    val originalName: String,
    val backupName: String,
    val stageName: String,
    val stageUri: String,
    val backupUri: String? = null,
    val publishedUri: String? = null,
    val isTree: Boolean,
    val location: OverwriteJournalLocation,
)

internal sealed interface OverwriteJournalReadResult {
    data object Missing : OverwriteJournalReadResult
    data class Loaded(val entries: List<OverwriteJournalEntry>) : OverwriteJournalReadResult
    data class Failed(val cause: Throwable) : OverwriteJournalReadResult
}

internal class OverwriteRecoveryJournal(
    private val file: () -> File,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val lock = Any()
    private val serializer = ListSerializer(OverwriteJournalEntry.serializer())

    fun readResult(): OverwriteJournalReadResult = synchronized(lock) {
        val target = file()
        if (!target.exists()) return@synchronized OverwriteJournalReadResult.Missing
        try {
            if (!target.isFile) {
                OverwriteJournalReadResult.Failed(IOException("Overwrite journal is not a file"))
            } else {
                OverwriteJournalReadResult.Loaded(json.decodeFromString(serializer, target.readText()))
            }
        } catch (cause: Throwable) {
            OverwriteJournalReadResult.Failed(cause)
        }
    }

    fun read(): List<OverwriteJournalEntry> = when (val result = readResult()) {
        OverwriteJournalReadResult.Missing -> emptyList()
        is OverwriteJournalReadResult.Loaded -> result.entries
        is OverwriteJournalReadResult.Failed -> emptyList()
    }

    fun upsert(entry: OverwriteJournalEntry) = synchronized(lock) {
        val existing = when (val result = readResult()) {
            OverwriteJournalReadResult.Missing -> emptyList()
            is OverwriteJournalReadResult.Loaded -> result.entries
            is OverwriteJournalReadResult.Failed ->
                throw IOException("覆盖恢复日志无法读取，已中止覆盖写入以保护原文件", result.cause)
        }
        val updated = existing.filterNot { it.id == entry.id } + entry
        writeLocked(updated)
    }

    fun remove(id: String) = synchronized(lock) {
        val current = when (val result = readResult()) {
            is OverwriteJournalReadResult.Loaded -> result.entries
            else -> return@synchronized
        }
        val remaining = current.filterNot { it.id == id }
        if (remaining.size != current.size) writeLocked(remaining)
    }

    fun write(entries: List<OverwriteJournalEntry>) = synchronized(lock) {
        writeLocked(entries)
    }

    private fun writeLocked(entries: List<OverwriteJournalEntry>) {
        val target = file()
        if (entries.isEmpty()) {
            target.delete()
            return
        }
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeText(json.encodeToString(serializer, entries))
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }
}

internal interface OverwriteRecoveryOps {
    fun entries(location: DownloadLocation): Map<String, String>
    fun displayName(uri: String): String?
    fun isPublishedTarget(uri: String, isTree: Boolean): Boolean = true
    fun rename(uri: String, newName: String, isTree: Boolean): String
    fun delete(uri: String)
}

internal fun recoverPendingOverwriteEntries(
    journal: OverwriteRecoveryJournal,
    ops: OverwriteRecoveryOps,
) {
    val pending = when (val result = journal.readResult()) {
        is OverwriteJournalReadResult.Loaded -> result.entries
        OverwriteJournalReadResult.Missing,
        is OverwriteJournalReadResult.Failed,
        -> return
    }
    if (pending.isEmpty()) return
    for (entry in pending) {
        try {
            val location = entry.location.toDownloadLocation()
            val currentEntries = ops.entries(location)
            val targetEntry = currentEntries.entries.firstOrNull {
                it.key.equals(entry.targetName, ignoreCase = true) ||
                    it.key.equals(entry.originalName, ignoreCase = true)
            }
            val backupEntry = currentEntries.entries.firstOrNull {
                it.key.equals(entry.backupName, ignoreCase = true)
            }
            val resolvedBackupUri = backupEntry?.value ?: entry.backupUri?.takeIf { candidate ->
                candidate != targetEntry?.value &&
                    runCatching { ops.displayName(candidate) }.getOrNull()?.equals(entry.backupName, ignoreCase = true) == true
            }
            val knownOwnTargets = setOfNotNull(entry.stageUri, entry.publishedUri)

            if (targetEntry != null) {
                val isOwnTarget = targetEntry.value in knownOwnTargets
                val confirmedPublished = isOwnTarget && ops.isPublishedTarget(targetEntry.value, entry.isTree)
                if (confirmedPublished) {
                    if (resolvedBackupUri != null && resolvedBackupUri != targetEntry.value) {
                        ops.delete(resolvedBackupUri)
                    }
                    if (entry.stageUri != targetEntry.value) {
                        val stageName = runCatching { ops.displayName(entry.stageUri) }.getOrNull()
                        if (stageName != null && stageName.equals(entry.stageName, ignoreCase = true)) {
                            runCatching { ops.delete(entry.stageUri) }
                        }
                    }
                    journal.remove(entry.id)
                } else if (isOwnTarget && resolvedBackupUri != null) {
                    // Crashed between MediaStore rename and IS_PENDING=0: discard pending stage and restore original backup.
                    ops.delete(targetEntry.value)
                    ops.rename(resolvedBackupUri, entry.originalName, entry.isTree)
                    journal.remove(entry.id)
                } else if (resolvedBackupUri == null) {
                    // Target already exists and no backup remains to restore.
                    journal.remove(entry.id)
                }
                // Otherwise an external/unverified target occupies the name while our backup still exists:
                // keep BOTH backup and journal entry untouched so original data is never destroyed.
            } else if (resolvedBackupUri != null) {
                if (entry.stageUri != resolvedBackupUri) {
                    runCatching { ops.delete(entry.stageUri) }
                }
                ops.rename(resolvedBackupUri, entry.originalName, entry.isTree)
                journal.remove(entry.id)
            } else {
                val stageName = runCatching { ops.displayName(entry.stageUri) }.getOrNull()
                if (stageName != null && stageName.equals(entry.stageName, ignoreCase = true)) {
                    runCatching { ops.delete(entry.stageUri) }
                }
                journal.remove(entry.id)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Retain the journal entry so the next startup can retry recovery.
        }
    }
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
    private val overwriteJournal = OverwriteRecoveryJournal(
        file = { File(context.filesDir, "download_overwrite_journal.json") },
    )
    private val music = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI

    override suspend fun recoverPendingOverwrites() = publication.withLock {
        recoverPendingOverwriteEntries(
            journal = overwriteJournal,
            ops = object : OverwriteRecoveryOps {
                override fun entries(location: DownloadLocation): Map<String, String> =
                    this@DownloadStorageManager.entries(location).mapValues { it.value.toString() }

                override fun displayName(uri: String): String? =
                    this@DownloadStorageManager.name(Uri.parse(uri))

                override fun isPublishedTarget(uri: String, isTree: Boolean): Boolean {
                    if (isTree || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
                    return resolver.query(
                        Uri.parse(uri),
                        arrayOf(MediaStore.MediaColumns.IS_PENDING),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        cursor.moveToFirst() && cursor.getInt(0) == 0
                    } ?: false
                }

                override fun rename(uri: String, newName: String, isTree: Boolean): String =
                    this@DownloadStorageManager.rename(Uri.parse(uri), newName, isTree).toString()

                override fun delete(uri: String) {
                    this@DownloadStorageManager.delete(Uri.parse(uri))
                }
            },
        )
    }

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
        beforePublish: suspend () -> Unit,
        onPublished: (uri: String, replaced: String?) -> Unit): String? {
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
                    beforePublish()
                    currentCoroutineContext().ensureActive()
                    val replaced = Uri.fromFile(target).takeIf { target.exists() }
                    withContext(NonCancellable) {
                        Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                        Uri.fromFile(target).toString().also { onPublished(it, replaced?.toString()) }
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
                beforePublish()
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    val journalId = existing?.let { nonce.toString() }
                    val backupName = existing?.let { "song-backup-$nonce.$suffix" }
                    var journalEntry = if (existing != null && journalId != null && backupName != null) {
                        OverwriteJournalEntry(
                            id = journalId,
                            targetName = fileName,
                            originalName = existing.key,
                            backupName = backupName,
                            stageName = temporary,
                            stageUri = uri.toString(),
                            backupUri = existing.value.toString(),
                            isTree = tree,
                            location = OverwriteJournalLocation.from(location),
                        ).also { overwriteJournal.upsert(it) }
                    } else null

                    val backup = existing?.let {
                        val renamedBackup = try {
                            rename(it.value, requireNotNull(backupName), tree)
                        } catch (security: SecurityException) {
                            journalId?.let { id -> runCatching { overwriteJournal.remove(id) } }
                            throw IllegalStateException("同名文件由其他应用创建，无法覆盖；请先手动删除或更换目录", security)
                        } catch (failure: Exception) {
                            journalId?.let { id -> runCatching { overwriteJournal.remove(id) } }
                            throw failure
                        }
                        journalEntry?.copy(backupUri = renamedBackup.toString())?.let { updated ->
                            journalEntry = updated
                            runCatching { overwriteJournal.upsert(updated) }
                        }
                        renamedBackup
                    }
                    val published = try {
                        rename(uri, fileName, tree).also { renamed ->
                            stage = renamed
                            check(name(renamed) == fileName) { "目标目录已存在同名文件" }
                            journalEntry?.copy(publishedUri = renamed.toString())?.let { updated ->
                                journalEntry = updated
                                runCatching { overwriteJournal.upsert(updated) }
                            }
                            if (!tree) check(resolver.update(renamed, ContentValues().apply { put("is_pending", 0) }, null, null) == 1)
                        }
                    } catch (failure: Exception) {
                        val stageCleaned = runCatching {
                            stage?.let { delete(it) }
                            stage = null
                        }
                        stageCleaned.exceptionOrNull()?.let(failure::addSuppressed)
                        val backupRestored = if (backup != null) {
                            runCatching { rename(backup, existing.key, tree) }.also {
                                it.exceptionOrNull()?.let(failure::addSuppressed)
                            }.isSuccess
                        } else true
                        if (journalId != null && stageCleaned.isSuccess && backupRestored) {
                            runCatching { overwriteJournal.remove(journalId) }
                        }
                        throw failure
                    }
                    stage = null
                    val backupCleaned = if (backup != null) runCatching { delete(backup) }.isSuccess else true
                    if (journalId != null && backupCleaned) {
                        runCatching { overwriteJournal.remove(journalId) }
                    }
                    onPublished(published.toString(), existing?.value?.toString())
                    published
                }
            }
            if (tree && saved != null) runCatching { refreshTreeFile(saved) }
            return saved?.toString()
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
