package com.songguomusic.app.data.download

import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.withPreferenceStore
import com.songguomusic.app.data.remote.*
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.player.PlaybackAudioFadeControllerTest.Overlap
import com.songguomusic.app.player.PlaybackFocusRequest
import com.songguomusic.app.player.PlaybackInvalidation
import com.songguomusic.app.player.PrimaryPlaybackController
import com.songguomusic.app.player.ScopedPlaybackCache
import com.songguomusic.app.player.SharedAudioFocusManager
import java.io.File
import java.io.IOException
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import javax.crypto.KeyGenerator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MultiSourceDownloadRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val track = Song(10003, "title", "artist", "", 0, 198000, null, 0, 0, MusicSource.NETEASE, "10003")
    private val quality = PlaybackQuality.LOSSLESS
    private val payload = byteArrayOf(-1, -5, 0, 0, 1, 2)
    private val headers = mapOf("User-Agent" to "fixture", "Referer" to "https://y.qq.com/",
        "Cookie" to "secret", "authorization" to "secret", "Proxy-Authorization" to "secret", "Other" to "secret")
    private val requests = java.util.Collections.synchronizedList(mutableListOf<Request>())
    private var saved = 0
    private var checks = 0
    private var rejectAt = 0
    private var names = emptyList<String>()
    private var customResponse: ((Call, Response.Builder) -> Response)? = null
    private var redirect: (Request) -> String? = { null }

    private var primary: PlatformSession? = null
    private var dedicatedSession: (suspend () -> NeteaseSession)? = null
    private var publish = false

    private fun identity(song: Song, q: PlaybackQuality, generation: String) = PlaybackRequestIdentity(song, q, true,
        PlaybackAuthorizationScope("42", "fixture", true, true, null, null,
            dedicated = true, platformCredentialGeneration = generation))

    private val storage = object : DownloadStorage {
        override fun choose(tree: Uri): DownloadLocation.CustomTree = error("no picker")
        override fun isUriAccessible(uri: Uri) = false
        @Suppress("UNCHECKED_CAST")
        override fun entries(location: DownloadLocation) = names.associateWith { null } as Map<String, Uri>
        override fun releaseUnusedTreePermissions(activeTreeUri: String?, referencedTreeUris: Set<String>) = Unit
        override suspend fun deleteSaved(uri: Uri, stillOwned: () -> Boolean) = Unit
        override suspend fun save(location: DownloadLocation, fileName: String, source: File, overwrite: Boolean,
            beforePublish: suspend () -> Unit, onPublished: (String, String?) -> Unit): String? {
            beforePublish()
            check(source.readBytes().takeLast(payload.size) == payload.toList())
            saved++
            if (publish) return "content://fixture/$fileName".also { onPublished(it, null) }
            return null
        }
    }

    private suspend fun runRepo(block: suspend (SongDownloadRepository) -> Unit) {
        val dir = folder.newFolder()
        val background = SupervisorJob()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val next = redirect(request)
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
            customResponse?.let { return@addInterceptor it(chain.call(), response) }
            response.code(if (next == null) 200 else 302).apply { if (next != null) header("Location", next) }
                .body(payload.toResponseBody()).build()
        }.build()
        withPreferenceStore(File(dir, "settings.preferences_pb")) { store ->
            val repo = SongDownloadRepository(storage, SettingsRepository(store), object : SongDownloadHistory {
                override suspend fun read() = HistoryLoadResult.Missing
                override suspend fun write(tasks: List<DownloadTask>) {
                    assertTrue(tasks.all { it.song.remoteHeaders.isEmpty() && it.song.remoteStreamUrl == null })
                }
            }, CoroutineScope(background + Dispatchers.IO), {}, { dir }, client, { song, q ->
                val host = if (song.source == MusicSource.QISHUI) "v1.douyinvod.com" else "fixture.qq.com"
                val media = ResolvedDownloadMedia(song.source, "https://$host/a?signature=private", "mp3", q,
                    payload.size.toLong(), headers)
                check("private" !in media.toString() && "secret" !in media.toString())
                val generation = dedicatedSession?.invoke()?.credentialGeneration ?: "old"
                val snapshot = RemoteMusicRepository.PlaybackResolutionSnapshot(identity(song, q, generation),
                    "42", "fixture", null, generation, false, null, true)
                resolveGrantedDownload({ snapshot }, { error("Unexpected expiry") }, { primary }) { media }
            }, { song, q, grant ->
                val generation = if (++checks == rejectAt) "new" else dedicatedSession?.invoke()?.credentialGeneration ?: "old"
                grant.requireCurrent(identity(song, q, generation), primary)
            }, { null })
            try {
                withTimeout(10000) { block(repo) }
            } finally {
                background.cancelAndJoin()
            }
            assertTrue(File(dir, "song_download_staging").listFiles().isNullOrEmpty())
        }
    }

    private suspend fun download(source: MusicSource): DownloadTask {
        requests.clear()
        checks = 0
        var terminal: DownloadTask? = null
        runRepo { repo ->
            assertEquals(1, repo.enqueueDownloads(listOf(track.copy(source = source)), quality))
            terminal = repo.tasks.first { it.singleOrNull()?.status in setOf(DownloadTaskStatus.FAILED,
                DownloadTaskStatus.CANCELLED) }.single()
        }
        return checkNotNull(terminal)
    }

    private suspend fun duringTransfer(source: MusicSource, change: suspend () -> Unit): DownloadTask {
        publish = true
        saved = 0
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        customResponse = { _, reply ->
            val stream = object : okio.ForwardingSource(Buffer().write(payload)) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    entered.complete(Unit)
                    check(release.await(10, TimeUnit.SECONDS))
                    return super.read(sink, byteCount)
                }
            }.buffer()
            reply.code(200).body(object : ResponseBody() {
                override fun contentLength() = payload.size.toLong()
                override fun contentType() = null
                override fun source() = stream
            }).build()
        }
        var terminal: DownloadTask? = null
        runRepo { repo ->
            repo.enqueueDownloads(listOf(track.copy(source = source)), quality)
            try {
                entered.await()
                assertEquals(DownloadTaskStatus.DOWNLOADING, repo.tasks.value.single().status)
                change()
            } finally { release.countDown() }
            terminal = repo.tasks.first { !it.single().status.isUnfinished }.single()
        }
        return checkNotNull(terminal)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun primaryLogoutOrReloginRevokesDedicatedDownloadWithoutChangingPlayback() = runBlocking {
        for (source in listOf(MusicSource.QQ, MusicSource.QISHUI)) {
            val loggedIn = PlatformSession(source, true, true, "7", credentialGeneration = "main")
            val scene = Overlap(this)
            val deck = scene.outgoing
            val focus = SharedAudioFocusManager({ PlaybackFocusRequest({ error("Unexpected focus request") }) {} },
                false, {}, { false }, {})
            val player = PrimaryPlaybackController(scene.accounts, focus, { deck.player }, { deck.media }, {}, { false })
            val media = player.identity(track.copy(source = source, remoteStreamUrl = "https://fixture.invalid/full",
                platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated")), 1)
            deck.media = media
            val invalidation = PlaybackInvalidation(ScopedPlaybackCache(scene.accounts), player, scene.fade,
                { null }, { false }, { fail() }, { fail() })
            for (after in listOf(null, loggedIn.copy(loggedIn = false), loggedIn.copy(credentialGeneration = "next"))) {
                primary = loggedIn
                val failure = duringTransfer(source) {
                    primary = after
                    if (source == MusicSource.QQ) invalidation.primaryQqChanged(true) { fail("QQ interrupted") }
                    else invalidation.primaryQishuiChanged(true) { fail("Qishui interrupted") }
                }
                assertEquals(DownloadTaskStatus.FAILED, failure.status)
                assertEquals("账号已变更，请重新下载", failure.errorMessage)
                assertNull(failure.savedUri)
                assertEquals(0, saved)
                assertSame(media, deck.media)
                assertTrue(deck.playing)
                assertTrue(scene.accounts.isCurrent(media.owner))
            }
            primary = null
            assertEquals(DownloadTaskStatus.COMPLETED, duringTransfer(source) {}.status)
        }
    }

    @Test fun sameNeteaseRefreshCompletesButRebindOrRightsChangesInvalidateTheGrant() = runBlocking {
        withPreferenceStore(File(folder.root, "auth.preferences_pb")) { store ->
            withPreferenceStore(File(folder.root, "private.preferences_pb")) { prefs ->
                val background = SupervisorJob()
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                var profile = NeteaseSessionProfile(42L, "test", vipType = 11, svipKnown = true, svipActive = true)
                val account = NeteasePlaybackAccountRepository(store, SettingsRepository(prefs), Json,
                    AccountSessionCipher { key }, { _, _ -> profile }, flowOf(null), { error("Unexpected main account") },
                    CoroutineScope(background + Dispatchers.IO))
                try {
                    val cookie = "MUSIC_U=fixture"
                    account.importCookie(cookie).getOrThrow()
                    dedicatedSession = { checkNotNull(account.activeSession()) }
                    val source = MusicSource.NETEASE
                    val original = account.activeSession()!!.credentialGeneration
                    val completed = duringTransfer(source) {
                        assertEquals(DedicatedRefreshOutcome.REFRESHED, account.refreshSessionAndSvipOutcome())
                    }
                    assertEquals(DownloadTaskStatus.COMPLETED, completed.status)
                    assertEquals(1, saved)
                    assertEquals(original, account.activeSession()!!.credentialGeneration)
                    profile = profile.copy(nickname = "renamed")
                    account.refreshSessionAndSvipOutcome()
                    assertEquals(profile, account.activeSession()!!.profile)
                    assertEquals(original, account.activeSession()!!.credentialGeneration)
                    val changed = duringTransfer(source) {
                        profile = profile.copy(svipActive = false)
                        account.refreshSessionAndSvipOutcome()
                    }
                    assertEquals(DownloadTaskStatus.FAILED, changed.status)
                    for (credentials in listOf(cookie, "MUSIC_U=replacement")) {
                        val rebound = duringTransfer(source) { account.importCookie(credentials).getOrThrow() }
                        assertEquals(DownloadTaskStatus.FAILED, rebound.status)
                        assertEquals(0, saved)
                    }
                    account.clearSession()
                    assertNull(account.activeSession())
                } finally { background.cancelAndJoin() }
            }
        }
    }

    @Test fun mixedCandidatesConflictNamesAndNormalizedQualities() = runBlocking {
        val songs = MusicSource.entries.map { track.copy(source = it, title = it.name) }
        assertEquals("flac", expectedExtensions(MusicSource.NETEASE, quality).first())
        assertEquals("m4a", expectedExtensions(MusicSource.QISHUI, PlaybackQuality.HIGH).first())
        assertEquals("mp3", expectedExtensions(MusicSource.QQ, PlaybackQuality.STANDARD).first())
        names = listOf("NETEASE" to "flac", "QQ" to "mp3", "QISHUI" to "m4a").map {
            EchoFileNaming.build(it.first, track.artist, it.second).uppercase()
        }
        runRepo { repo ->
            val preview = repo.inspectConflicts(songs + songs, quality)
            assertEquals(3, preview.totalCount)
            assertEquals(3, preview.conflictCount)
            assertEquals(names.toSet(), preview.sampleConflictNames.toSet())
            assertEquals(3, repo.enqueueDownloads(songs + songs, PlaybackQuality.HI_RES))
            assertEquals(mapOf(MusicSource.NETEASE to PlaybackQuality.HI_RES, MusicSource.QQ to PlaybackQuality.JYMASTER,
                MusicSource.QISHUI to quality), repo.tasks.value.associate { it.song.source to it.requestedQuality })
        }
    }

    @Test fun legacyPreferenceSurvivesIndependentNormalizedWrites() = runBlocking {
        withPreferenceStore(File(folder.root, "prefs.preferences_pb")) { store ->
            val key = stringPreferencesKey("download_quality")
            store.edit { it[key] = "hires" }
            val settings = SettingsRepository(store)
            assertEquals(PlaybackQuality.HI_RES, settings.defaultDownloadQuality.first())
            assertEquals(quality, settings.downloadQuality(MusicSource.QQ).first())
            assertEquals(quality, settings.downloadQuality(MusicSource.QISHUI).first())
            settings.setDownloadQuality(MusicSource.QQ, PlaybackQuality.HI_RES)
            settings.setDownloadQuality(MusicSource.QISHUI, PlaybackQuality.HIGH)
            assertEquals("hires", store.data.first()[key])
            settings.setDefaultDownloadQuality(PlaybackQuality.STANDARD)
            assertEquals(mapOf(MusicSource.NETEASE to PlaybackQuality.STANDARD, MusicSource.QQ to PlaybackQuality.JYMASTER,
                MusicSource.QISHUI to PlaybackQuality.HIGH), settings.downloadQualityPreferences.first())
        }
    }

    @Test fun switchRoundTripCannotResurrectAGrantAndDoesNotAffectOtherSources() = runBlocking {
        withPreferenceStore(File(folder.root, "toggle.preferences_pb")) { store ->
            val settings = SettingsRepository(store)
            for (source in DownloadableMusicSources) {
                val before = DownloadableMusicSources.associateWith { settings.playbackSwitchRevision(it) }
                val song = track.copy(source = source)
                fun identity(revision: Long, dedicated: Boolean = true, cookie: String? = "a", vip: Int? = 1) =
                    PlaybackRequestIdentity(song, quality, true, PlaybackAuthorizationScope("42", cookie, null,
                        true, null, null, dedicated, platformVipType = vip, switchRevision = revision))
                val revision = before.getValue(source)
                val grant = RemoteMusicRepository.DownloadGrant(ResolvedDownloadMedia(source, "https://cdn.example.org/audio",
                    "mp3", quality, 0), identity(revision))
                grant.requireCurrent(identity(revision))
                for (enabled in listOf(true, false)) when (source) {
                    MusicSource.NETEASE -> settings.setPrivatePlaybackAccountEnabled(enabled)
                    MusicSource.QQ -> settings.setQqDedicatedPlaybackAccountEnabled(enabled)
                    MusicSource.QISHUI -> settings.setQishuiDedicatedPlaybackAccountEnabled(enabled)
                    else -> fail()
                }
                val after = settings.playbackSwitchRevision(source)
                for (changed in listOf(identity(after), identity(revision, false), identity(revision, cookie = "b"),
                    identity(revision, cookie = null), identity(revision, vip = 0))) {
                    assertThrows(IllegalStateException::class.java) { grant.requireCurrent(changed) }
                }
                for (other in DownloadableMusicSources - source) {
                    assertEquals(before[other], settings.playbackSwitchRevision(other))
                }
            }
        }
    }

    @Test fun originChangePermanentlyDropsRefererAndNoCredentialsEverLeaveTheApp() = runBlocking {
        val client = SongHttpClients().downloadCdn
        assertSame(CookieJar.NO_COOKIES, client.cookieJar)
        assertSame(Authenticator.NONE, client.authenticator)
        assertSame(Authenticator.NONE, client.proxyAuthenticator)
        assertFalse(client.followRedirects || client.followSslRedirects)
        assertTrue(client.interceptors.isEmpty())
        redirect = { when (it.url.encodedPath) {
            "/a" -> "/b"
            "/b" -> "https://next.qq.com/c"
            "/c" -> "https://fixture.qq.com/d"
            else -> null
        } }
        download(MusicSource.QQ)
        assertEquals(1, saved)
        assertEquals(listOf(true, true, false, false), requests.map { it.header("Referer") != null })
        for (request in requests) {
            assertEquals("fixture", request.header("User-Agent"))
            for (name in listOf("Cookie", "Authorization", "Proxy-Authorization", "Other")) assertNull(request.header(name))
        }
    }

    @Test fun disallowsDowngradeUserInfoPrivateHostsMissingPathsAndSixthRedirect() = runBlocking {
        for (bad in listOf("http://next.qq.com/c", "https://u:p@next.qq.com/c", "https://127.0.0.1/a",
            "https://[::1]/a", "https://cdn.qq.com/", "https://bad_host.qq.com/file")) {
            redirect = { bad }
            assertEquals(DownloadTaskStatus.FAILED, download(MusicSource.QQ).status)
            assertEquals(1, requests.size)
        }
        redirect = { "https://douyinvod.com.example.org/c" }
        assertEquals(DownloadTaskStatus.FAILED, download(MusicSource.QISHUI).status)
        assertEquals(1, requests.size)
        redirect = { "/loop" }
        assertEquals(DownloadTaskStatus.FAILED, download(MusicSource.NETEASE).status)
        assertEquals(6, requests.size)
        assertEquals(0, saved)
    }

    @Test fun mismatchedAuthorityStopsEverySourceAfterTransferBeforeSavingOrAtPublication() = runBlocking {
        for (source in DownloadableMusicSources) for (check in 1..3) {
            rejectAt = check
            val failure = download(source)
            assertEquals(DownloadTaskStatus.FAILED, failure.status)
            assertEquals("账号已变更，请重新下载", failure.errorMessage)
            assertEquals(check, checks)
            assertEquals(0, saved)
        }
    }

    @Test fun resumeAppendsOnlyTheExactTailAndRefetchesMalformedPartialResponsesFromZero() = runBlocking {
        val etag = "\"fixture\""
        for (reply in listOf("tail", "full", "badRange", "badTag")) {
            val blocked = CompletableDeferred<Unit>()
            saved = 0
            requests.clear()
            customResponse = { call, response ->
                response.header("ETag", etag)
                when {
                    requests.size == 1 -> {
                        val stream = object : Source {
                            private var sent = false
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                if (!sent) {
                                    sent = true
                                    sink.write(payload, 0, 3)
                                    return 3L
                                }
                                blocked.complete(Unit)
                                val deadline = System.nanoTime() + 5_000_000_000L
                                while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                                throw IOException("closed")
                            }
                            override fun close() = Unit
                            override fun timeout() = Timeout.NONE
                        }.buffer()
                        response.code(200).body(object : ResponseBody() {
                            override fun contentLength() = payload.size.toLong()
                            override fun contentType() = null
                            override fun source() = stream
                        }).build()
                    }
                    requests.size == 2 && reply != "full" -> {
                        if (reply != "badRange") response.header("Content-Range", "bytes 3-5/6")
                        if (reply == "badTag") response.header("ETag", "\"changed\"")
                        val tail = if (reply == "tail") payload.copyOfRange(3, 6) else byteArrayOf(99, 99, 99)
                        response.code(206).body(tail.toResponseBody()).build()
                    }
                    else -> response.code(200).body(payload.toResponseBody()).build()
                }
            }
            runRepo { repo ->
                repo.enqueueDownloads(listOf(track), quality)
                val id = repo.tasks.value.single().taskId
                blocked.await()
                repo.pauseTask(id)
                assertEquals(3L, repo.tasks.value.single().downloadedBytes)
                repo.resumeTask(id)
                val terminal = repo.tasks.first { !it.single().status.isUnfinished }.single()
                assertEquals(DownloadTaskStatus.CANCELLED, terminal.status)
                assertEquals(1, saved)
                assertEquals("bytes=3-", requests[1].header("Range"))
                assertEquals(etag, requests[1].header("If-Range"))
                assertEquals(if (reply.startsWith("bad")) 3 else 2, requests.size)
                if (requests.size > 2) {
                    assertNull(requests[2].header("Range"))
                    assertNull(requests[2].header("If-Range"))
                }
            }
        }
    }

    @Test fun resumeRequiresStrongMatchingValidatorAndExactCompleteTail() {
        val tag = "\"v1\""
        fun total(range: String?, current: String? = tag, length: Long = 6) =
            verifiedRangeTotal(4, 10, length, tag, current, range)
        assertEquals(10L, total("bytes 4-9/10"))
        for (invalid in listOf(null, "", "bytes 0-9/10", "bytes 4-8/10", "bytes 4-9/11", "bytes 4-9/*",
            "bytes 4-9/999999999999999999999999")) assertNull(total(invalid))
        for (bad in listOf(null, "", "\"\"", "W/\"v1\"", "v1", "\"v1\" \"v2\"")) {
            assertNull(strongETag(bad))
            assertNull(total("bytes 4-9/10", bad))
        }
        assertNull(total("bytes 4-9/10", "\"v2\""))
        assertNull(total("bytes 4-9/10", length = 5))
    }
}
