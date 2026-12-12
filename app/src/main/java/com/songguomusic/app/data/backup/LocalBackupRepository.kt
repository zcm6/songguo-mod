package com.songguomusic.app.data.backup

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.db.AppDatabase
import com.songguomusic.app.data.listening.*
import com.songguomusic.app.data.musicarchive.*
import com.songguomusic.app.data.prefs.*
import com.songguomusic.app.data.remote.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class BackupExportResult(
    val bytes: Int,
    val listeningEvents: Int,
    val legacyDays: Int,
    val playlists: Int,
    val skippedUndecryptableCredentials: Int,
)

@Singleton
class LocalBackupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: AppDatabase,
    private val records: ListeningRecordRepository,
    private val archive: MusicArchiveRepository = MusicArchiveRepository(database, records),
) {
    private val lock = Mutex()
    private fun stores(): Map<String, DataStore<Preferences>> = with(context) { linkedMapOf(
        "settings" to dataStore, "listening_stats" to statsDataStore,
        "playback_session" to sessionDataStore, "search_preferences" to searchPreferencesStore,
        "mine_layout" to mineLayoutStore, "recommendation_layout" to recommendationLayoutStore,
        "library_history" to libraryHistoryStore, "netease_auth" to neteaseAuthStore,
        "platform_accounts" to platformAccountStore, "spotify_session" to spotifyDataStore,
    ) }

    // App/signing-key scoped ID stays local inside the encrypted archive; prevents MediaStore ID mix-ups.
    @android.annotation.SuppressLint("HardwareIds")
    private fun device() = MessageDigest.getInstance("SHA-256").digest(
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty().toByteArray()
    ).joinToString("") { "%02x".format(it) }

    private data class SnapshotCapture(
        val backup: LocalBackup,
        val skippedUndecryptableCredentials: Int,
    )

    internal suspend fun snapshot(): LocalBackup = captureSnapshot().backup

    private suspend fun captureSnapshot(): SnapshotCapture = withContext(Dispatchers.IO) {
        records.initializeAndImportLegacy()
        var skippedCredentials = 0
        val neteaseCrypto by lazy { NeteaseSessionCrypto() }
        val platformCrypto by lazy { PlatformSecretCrypto() }
        val prefs = stores().mapValues { (name, store) ->
            val current = if (name == "playback_session")
                PlaybackSessionStorage.snapshotForBackup(store, context.playbackProgressDataStore)
            else store.data.first()
            buildMap {
                for ((prefKey, value) in current.asMap()) {
                    val key = prefKey.name
                    // Recommendations and cached profiles are disposable; incomplete OAuth handshakes are not sessions.
                    if (key.endsWith("daily_songs_json") || key == "bodian_daily_songs_v2_json" ||
                        key == "qishui_profile_encrypted_v1" || key in EXCLUDED_KEYS) continue
                    val raw: Any = when {
                        name == "netease_auth" && key == "cookie_ciphertext" -> {
                            val plain = (value as? String)?.takeIf(String::isNotBlank)?.let {
                                runCatching { neteaseCrypto.decrypt(it) }.getOrNull()
                            }
                            if (plain.isNullOrBlank()) {
                                skippedCredentials++
                                continue
                            }
                            plain
                        }
                        name == "platform_accounts" && key.endsWith("_cookie_encrypted") -> {
                            val plain = (value as? String)?.takeIf(String::isNotBlank)?.let {
                                runCatching { platformCrypto.decrypt(it) }.getOrNull()
                            }
                            if (plain.isNullOrBlank()) {
                                skippedCredentials++
                                continue
                            }
                            plain
                        }
                        else -> value
                    }
                    put(key, encode(raw))
                }
            }
        }
        val backup = database.withTransaction {
            fun rows(sql: String, read: (android.database.Cursor) -> BackupRow): List<BackupRow> =
                database.openHelper.readableDatabase.query(sql).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(read(cursor)) }
                }
            LocalBackup(
                format = 3,
                appVersion = BuildConfig.VERSION_CODE,
                createdAt = System.currentTimeMillis(),
                device = device(),
                preferences = prefs,
                favorites = rows("SELECT songId,addedAt FROM favorites") { BackupRow(it.getLong(0), it.getLong(1)) },
                playlists = rows("SELECT id,createdAt,name FROM playlists") { BackupRow(it.getLong(0), it.getLong(1), it.getString(2)) },
                playlistSongs = rows("SELECT playlistId,addedAt,songId FROM playlist_songs") { BackupRow(it.getLong(0), it.getLong(1), song = it.getLong(2)) },
                recent = rows("SELECT songId,playedAt FROM recent_plays") { BackupRow(it.getLong(0), it.getLong(1)) },
                listeningRecords = records.snapshotForBackup(),
                musicArchive = archive.snapshotForBackup(),
            )
        }
        SnapshotCapture(backup, skippedCredentials)
    }

    internal suspend fun export(uri: Uri, password: CharArray): BackupExportResult = lock.withLock {
        withContext(Dispatchers.IO) {
            var written = false
            try {
                val captured = captureSnapshot()
                val backup = captured.backup
                val encrypted = BackupCodec.encrypt(backup, password)
                val size = encrypted.size
                try {
                    check(size > 0) { "备份数据生成失败" }
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选文件" }
                        .use { stream ->
                            stream.write(encrypted)
                            stream.flush()
                            (stream as? FileOutputStream)?.fd?.sync()
                        }
                    written = true
                } finally {
                    encrypted.fill(0)
                }
                BackupExportResult(
                    bytes = size,
                    listeningEvents = backup.listeningRecords?.events?.size ?: 0,
                    legacyDays = backup.listeningRecords?.legacyDays?.size ?: 0,
                    playlists = backup.playlists.size,
                    skippedUndecryptableCredentials = captured.skippedUndecryptableCredentials,
                )
            } catch (error: Exception) {
                if (!written) {
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
                throw error
            }
        }
    }

    internal suspend fun inspect(uri: Uri, password: CharArray): LocalBackup = withContext(Dispatchers.IO) {
        val bytes = checkNotNull(context.contentResolver.openInputStream(uri)) { "无法读取所选文件" }
            .use(BackupCodec::read)
        try { BackupCodec.decrypt(bytes, password).also(::validate) } finally { bytes.fill(0) }
    }

    internal fun sameDevice(backup: LocalBackup) = backup.device == device()

    /** Prepare replacement files only; live repositories continue untouched until process restart. */
    internal suspend fun stage(backup: LocalBackup) = lock.withLock {
        withContext(Dispatchers.IO) {
            validate(backup)
            val root = BackupInstaller.folder(context.dataDir)
            check(!File(root, "ready").exists()) { "已有待恢复数据，请先重启应用" }
            root.deleteRecursively()
            check(root.mkdirs())
            try {
                val sameDevice = sameDevice(backup)
                val listening = recordsForRestore(backup, sameDevice)
                val memories = archiveForRestore(backup, sameDevice)
                val neteaseCrypto by lazy { NeteaseSessionCrypto() }
                val platformCrypto by lazy { PlatformSecretCrypto() }
                for ((name, values) in backup.preferences) {
                    val prefs = mutablePreferencesOf()
                    for ((key, entry) in values) {
                        // MediaStore IDs and private background files are device-local and cannot migrate across installs.
                        if (!sameDevice && name == "playback_session") continue
                        if (!sameDevice && name == "settings" && key in DEVICE_LOCAL_BACKGROUND_KEYS) continue
                        val local = when {
                            name == "netease_auth" && key == "cookie_ciphertext" -> {
                                if (entry.value.isBlank()) continue
                                val encrypted = runCatching { neteaseCrypto.encrypt(entry.value) }.getOrNull() ?: continue
                                entry.copy(value = encrypted)
                            }
                            name == "platform_accounts" && key.endsWith("_cookie_encrypted") -> {
                                if (entry.value.isBlank()) continue
                                val encrypted = runCatching { platformCrypto.encrypt(entry.value) }.getOrNull() ?: continue
                                entry.copy(value = encrypted)
                            }
                            else -> entry
                        }
                        put(prefs, key, local)
                    }
                    val file = File(root, "new/files/datastore/$name.preferences_pb")
                    check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                    val job = SupervisorJob()
                    try {
                        val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job), produceFile = { file })
                        store.updateData { prefs }
                    } finally { job.cancelAndJoin() }
                }
                val file = File(root, "new/${BackupInstaller.DATABASE_PATH}")
                check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                val callback = object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE favorites (songId INTEGER NOT NULL PRIMARY KEY, addedAt INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE playlist_songs (playlistId INTEGER NOT NULL, songId INTEGER NOT NULL, addedAt INTEGER NOT NULL, PRIMARY KEY(playlistId,songId))")
                        db.execSQL("CREATE TABLE recent_plays (songId INTEGER NOT NULL PRIMARY KEY, playedAt INTEGER NOT NULL)")
                        ListeningRecordSchema.createStatements.forEach(db::execSQL)
                        // Start from the same v3 shape as migration, including v4 derived columns and v5 indices.
                        AppDatabase.MIGRATION_3_4.migrate(db)
                        AppDatabase.MIGRATION_4_5.migrate(db)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                        error("隔离恢复数据库版本不兼容")
                }
                FrameworkSQLiteOpenHelperFactory().create(
                    SupportSQLiteOpenHelper.Configuration.builder(context)
                        .name(file.absolutePath).callback(callback).build()
                ).use { helper ->
                    val db = helper.writableDatabase
                    db.beginTransaction()
                    try {
                        backup.playlists.forEach { db.execSQL("INSERT INTO playlists VALUES(?,?,?)", arrayOf<Any>(it.id, it.name, it.time)) }
                        if (sameDevice) {
                            backup.favorites.forEach { db.execSQL("INSERT INTO favorites VALUES(?,?)", arrayOf(it.id, it.time)) }
                            backup.playlistSongs.forEach { db.execSQL("INSERT INTO playlist_songs VALUES(?,?,?)", arrayOf(it.id, it.song, it.time)) }
                            backup.recent.forEach { db.execSQL("INSERT INTO recent_plays VALUES(?,?)", arrayOf(it.id, it.time)) }
                        }
                        ListeningRecordSchema.restoreInto(db, listening)
                        MusicArchiveSchema.restoreInto(db, memories)
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                }
                BackupInstaller.write(File(root, "ready"), byteArrayOf(1))
            } catch (error: Exception) {
                root.deleteRecursively()
                throw error
            }
        }
    }

    fun consumeResult(): String? {
        val file = File(context.noBackupFilesDir, "restore_result")
        return if (file.exists()) file.readText().also { file.delete() } else null
    }

    private fun encode(value: Any): BackupValue = when (value) {
        is String -> BackupValue("string", value)
        is Boolean -> BackupValue("boolean", value.toString())
        is Int -> BackupValue("int", value.toString())
        is Long -> BackupValue("long", value.toString())
        is Float -> {
            require(value.isFinite()) { "存在无效的浮点配置项" }
            BackupValue("float", value.toString())
        }
        is Double -> {
            require(value.isFinite()) { "存在无效的浮点配置项" }
            BackupValue("double", value.toString())
        }
        is Set<*> -> {
            val items = value.map { item ->
                require(item is String) { "存在暂不支持的集合元素类型" }
                item
            }.sorted()
            BackupValue("string_set", backupJson.encodeToString(items))
        }
        is ByteArray -> BackupValue("byte_array", Base64.getEncoder().encodeToString(value))
        else -> error("存在暂不支持的数据类型")
    }

    private fun put(prefs: MutablePreferences, key: String, value: BackupValue) {
        when (value.type) {
            "string" -> prefs[stringPreferencesKey(key)] = value.value
            "boolean" -> prefs[booleanPreferencesKey(key)] = value.value.toBooleanStrict()
            "int" -> prefs[intPreferencesKey(key)] = value.value.toInt()
            "long" -> prefs[longPreferencesKey(key)] = value.value.toLong()
            "float" -> prefs[floatPreferencesKey(key)] = value.value.toFloat().also { require(it.isFinite()) }
            "double" -> prefs[doublePreferencesKey(key)] = value.value.toDouble().also { require(it.isFinite()) }
            "string_set" -> {
                val items = backupJson.decodeFromString<List<String>>(value.value)
                require(items.size <= MAX_STRING_SET_ITEMS) { "备份集合字段超出安全上限" }
                prefs[stringSetPreferencesKey(key)] = items.toSet()
            }
            "byte_array" -> {
                val decoded = Base64.getDecoder().decode(value.value)
                require(decoded.size <= MAX_BYTE_ARRAY_BYTES) { "备份二进制字段超出安全上限" }
                prefs[byteArrayPreferencesKey(key)] = decoded
            }
            else -> error("未知备份字段类型")
        }
    }

    internal fun validate(backup: LocalBackup) {
        require(backup.format in 1..3) { "请更新松果SONG后恢复此备份" }
        BackupCodec.validateContents(backup)
        require(backup.preferences.keys == BackupInstaller.stores.toSet()) { "备份数据不完整" }
        backup.preferences.forEach { (store, values) ->
            require(values.size <= 2000)
            values.forEach { (name, value) ->
                val expected = KNOWN_TYPES[store]?.get(name) ?: if (name in KNOWN_STRINGS[store].orEmpty() ||
                    store == "library_history" && name.startsWith("collection_")) "string" else null
                // Retain obsolete preferences from earlier app versions with their original primitive type.
                require(name.length in 1..512 && (expected == null || value.type == expected)) { "备份字段类型不兼容" }
                put(mutablePreferencesOf(), name, value)
            }
        }
        require(backup.favorites.size <= 100_000 && backup.playlists.size <= 10_000 && backup.playlistSongs.size <= 200_000 && backup.recent.size <= 100_000)
        require(backup.playlists.map { it.id }.distinct().size == backup.playlists.size)
        require(backup.favorites.map { it.id }.distinct().size == backup.favorites.size)
        require(backup.recent.map { it.id }.distinct().size == backup.recent.size)
        require(backup.playlistSongs.map { it.id to it.song }.distinct().size == backup.playlistSongs.size)
        val ids = backup.playlists.mapTo(hashSetOf()) { it.id }
        require(backup.playlistSongs.all { it.id in ids })
        require(backup.playlists.all { it.id > 0 && it.name.length <= 4096 })
    }

    private fun archiveForRestore(backup: LocalBackup, sameDevice: Boolean): MusicArchiveBackup {
        val original = backup.musicArchive ?: return MusicArchiveBackup()
        if (sameDevice) return original
        // Personal writing and the original identity remain portable; a destination content URI is not.
        return original.copy(memories = original.memories.map { memory ->
            val reference = memory.track
            if (reference?.metadata?.coverUri?.startsWith("content:") == true) {
                memory.copy(track = reference.copy(metadata = reference.metadata.copy(coverUri = null)))
            } else memory
        })
    }

    private suspend fun recordsForRestore(backup: LocalBackup, sameDevice: Boolean): ListeningRecordBackup {
        backup.listeningRecords?.let { original ->
            if (sameDevice) return original
            // A content URI can refer to an unrelated file on the destination device.
            return original.copy(events = original.events.map { event ->
                val cover = event.metadata.coverUri
                if (cover?.startsWith("content:") == true) event.copy(metadata = event.metadata.copy(coverUri = null)) else event
            })
        }
        val prefs = backup.preferences["listening_stats"].orEmpty()
        val raw = prefs["listen_history_v2"]?.value.orEmpty()
        val old = try {
            if (raw.isBlank()) emptyList() else backupJson.decodeFromString<List<StoredListeningDay>>(raw)
        } catch (_: Exception) { throw IllegalArgumentException("旧听歌汇总格式不完整，未修改当前数据") }
        old.forEach { LocalDate.parse(it.date); require(it.listenedMs >= 0) { "旧听歌时长不完整" } }
        val days = old.distinctBy(StoredListeningDay::date)
            .map { ListeningLegacyDay(it.date, it.listenedMs, it.songKeys) }.toMutableList()
        val date = prefs["listen_date"]?.value.orEmpty()
        if (date.isNotBlank()) LocalDate.parse(date)
        if (date.isNotBlank() && days.none { it.date == date }) {
            val ms = prefs["listen_ms"]?.value?.toLongOrNull() ?: 0
            require(ms >= 0) { "旧听歌时长不完整" }
            days += ListeningLegacyDay(
                date,
                ms,
                prefs["listen_songs"]?.value.orEmpty().split(',').filter(String::isNotBlank),
            )
        }
        return ListeningRecordBackup(
            legacyDays = days,
            state = ListeningRecordState(
                migrationCompleted = true,
                cutoverEpochMs = backup.createdAt,
                legacyDeviceScopeId = if (sameDevice) records.deviceScopeId() else "restored:${backup.device}",
            ),
        )
    }

    private companion object {
        const val MAX_STRING_SET_ITEMS = 10_000
        const val MAX_BYTE_ARRAY_BYTES = 4 * 1024 * 1024
        val backupJson = Json { ignoreUnknownKeys = true }
        val EXCLUDED_KEYS = setOf("pkce_verifier", "oauth_state", "last_update_check_ms", "private_radar_json")
        val DEVICE_LOCAL_BACKGROUND_KEYS = setOf("home_background_image_v1", "home_background_source_v1", "home_background_crop_v1")
        val KNOWN_TYPES = mapOf(
            "settings" to mapOf(
                "private_playback_account_enabled" to "boolean",
                "resume_after_interruption" to "boolean",
                "allow_concurrent_playback" to "boolean",
                "neighbor_prefetch_count_v1" to "int",
                "immersive_shelf_open" to "boolean",
                "show_lyrics_translation" to "boolean",
                "only_logged_in_search_sources" to "boolean",
                "archive_include_short_previews" to "boolean",
                "skip_listening_day_replay_prompt_v1" to "boolean",
                "lyrics_offset_ms" to "long",
                "lyrics_font_size_sp" to "float",
                "last_update_check_ms" to "long",
                "font_color_argb_v1" to "long",
            ),
            "playback_session" to mapOf(
                "session_index" to "int",
                "session_position" to "long",
                "session_ordered_history_day" to "boolean",
                "session_history_replay_epoch_day" to "long",
            ),
            "listening_stats" to mapOf("listen_ms" to "long"),
            "mine_layout" to mapOf("accounts_expanded" to "boolean"),
            "recommendation_layout" to mapOf("home_hidden_modules_v1" to "string_set"),
            "platform_accounts" to mapOf(
                "kugou_concept_benefit_attempts" to "string_set",
                "bodian_daily_checkin_days" to "string_set",
            ),
            "spotify_session" to mapOf("expires_at" to "long"),
        )
        val KNOWN_STRINGS = mapOf(
            "settings" to setOf(
                "play_mode", "netease_playback_quality", "qq_playback_quality", "kugou_playback_quality",
                "qishui_playback_quality", "bodian_playback_quality",
                "listening_calendar_excluded_sources_v1", "player_menu_material_mode_v1",
                "liquid_glass_configuration_v1", "animation_speed_v1", "emily_visual_settings_v1",
                "home_background_image_v1", "home_background_source_v1", "home_background_crop_v1",
                "archive_collection_v1",
            ),
            "playback_session" to setOf(
                "session_ids", "session_source", "recent_sessions", "session_songs", "session_playlist",
                "session_stable_keys", "session_recent_account_owner_v1", "session_startup_song_v1",
                "session_queue_revision_v1",
            ),
            "listening_stats" to setOf("listen_date", "listen_songs", "listen_history_v2", "daily_heart_activity_v1"),
            "search_preferences" to setOf("query_history_v1", "selected_source"),
            "mine_layout" to setOf(
                "module_order", "account_order", "playlist_order_v1",
                "selected_playlist_source", "source_switcher_selection",
            ),
            "recommendation_layout" to setOf("provider_order", "home_module_order_v1"),
            "library_history" to setOf("visits_v1", "category"),
            "netease_auth" to setOf("cookie_ciphertext", "profile_json"),
            "platform_accounts" to setOf(
                "qq_cookie_encrypted", "kugou_cookie_encrypted",
                "kugou_standard_cookie_encrypted", "kugou_concept_cookie_encrypted",
                "qishui_cookie_encrypted", "bodian_cookie_encrypted",
            ),
            "spotify_session" to setOf("client_id", "access_token", "refresh_token", "pkce_verifier", "oauth_state"),
        )
    }
}
