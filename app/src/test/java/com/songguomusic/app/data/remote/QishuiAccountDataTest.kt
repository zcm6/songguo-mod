package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.util.RecentAccessIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiAccountDataTest {
    private val initial = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true, credentialGeneration = "login-A")
    private val profileJson = """{"status_code":0,"data":{"my_info":{"user_id":"101","nickname":"甲","medium_avatar_url":{"url_list":["https://img.example/avatar.jpg"]},"vip_info":{"is_vip":false}}}}"""

    private fun root(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    @Test fun firstIdentityAndRestoredProfileUseTheInitiatingLogin() {
        val profile = parseQishuiProfile(root(profileJson), initial.credentialGeneration)
        val current = requireNotNull(profile.applyTo(initial))
        assertEquals("101", current.userId)
        assertEquals("甲", current.nickname)
        assertEquals("https://img.example/avatar.jpg", current.avatarUrl)
        assertTrue(current.vipKnown)
        assertEquals(0, current.vipType)
        val encoded = Json.encodeToString(QishuiProfile.serializer(), profile)
        val persisted = Json.decodeFromString(QishuiProfile.serializer(), encoded)
        assertEquals(current, persisted.applyTo(initial))
        assertEquals(current, persisted.applyTo(current))
        assertNull(persisted.applyTo(null))
        assertNull(persisted.applyTo(initial.copy(loggedIn = false)))
        assertNull(persisted.applyTo(initial.copy(credentialGeneration = "login-B")))
        assertNull(persisted.applyTo(current.copy(credentialGeneration = "same-account-new-login")))
        assertNull(persisted.applyTo(current.copy(userId = "202")))
        assertNull(persisted.applyTo(initial.copy(source = MusicSource.QQ)))
    }

    @Test fun incompleteProfilePreservesKnownFieldsAndConflictingIdentityIsRejected() {
        val active = requireNotNull(parseQishuiProfile(root(profileJson), "login-A").applyTo(initial))
        val minimal = parseQishuiProfile(root("""{"data":{"user":{"id":"101"}}}"""), "login-A")
        assertEquals(active, minimal.applyTo(active))
        val withoutVip = requireNotNull(minimal.applyTo(initial))
        assertFalse(withoutVip.vipKnown)
        for (raw in listOf(
            """{"status_code":7,"data":{"user":{"id":"101"}}}""",
            """{"data":{"user_id":"202","user":{"user_id":"101"}}}""",
            """{"data":{"user":{"nickname":"甲","album":{"id":"101"}}}}""",
        )) assertThrows(IllegalStateException::class.java) { parseQishuiProfile(root(raw), "login-A") }
    }

    @Test fun allPagesContributeOnlyTypedTrackIdentitiesBeforeChoosingUnlike() = runBlocking {
        val cursors = mutableListOf<String>()
        val writes = mutableListOf<Boolean>()
        val result = readQishuiFavorites { cursor ->
            cursors.add(cursor)
            when (cursor) {
                "" -> root("""{"status_code":0,"data":{"media_list":[{"type":"album","id":"700","tracks":[{"id":"701"}]},{"media":{"artist":{"id":"702"}}},{"type":"playlist","track_id":"703"}],"has_more":1,"next_cursor":"opaque+/=","total":6}}""")
                "opaque+/=" -> root("""{"data":{"media_list":[{"media":{"track_wrapper":{"track":{"id":"704","album":{"id":"700"}}}}},{"track_id":"705","album":{"id":"700"}},{"type":"track","media_id":"706","artist":{"id":"702"}}],"has_more":0,"total_count":6}}""")
                else -> error("Unexpected cursor")
            }
        }
        assertEquals(listOf("", "opaque+/="), cursors)
        assertEquals(setOf("704", "705", "706"), result.trackIds)
        assertTrue(result.allItemsRecognized)
        for (id in listOf("700", "701", "702", "703", "missing")) assertEquals(false, result.liked(id))
        assertFalse(applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, null, { result.liked("704") }) { writes.add(it) })
        assertEquals(listOf(false), writes)
    }

    @Test fun unknownMediaAllowsPositiveEvidenceAndPreventsANegativeOrAWrite() = runBlocking {
        val observations = readQishuiFavorites { root("""{"data":{"media_list":[{"type":"track","id":"1"},{"type":"future","track":{"id":"2"}},{"id":"3","album":{"id":"4"}},{"type":"artist","media":{"type":"track","id":"5"}}],"has_more":false}}""") }
        assertEquals(true, observations.liked("1"))
        assertFalse(observations.allItemsRecognized)
        for (id in listOf("2", "3", "4", "5", "absent")) assertNull(observations.liked(id))
        val previous = FavoriteStateLedger().apply { bind("101") }
        val read = previous.beginRead()
        previous.acceptList(read, setOf("QISHUI:2"), complete = true, now = 1)
        previous.endRead(read)
        val partial = previous.beginRead()
        assertTrue(observations.accept(previous, partial, now = 2))
        assertFalse(requireNotNull(previous.confirmed).complete)
        assertNull(previous.lookup("QISHUI:absent"))
        val known = previous.confirmed
        val failure = runCatching {
            applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, null, { observations.liked("2") }) { error("unexpected write") }
        }.exceptionOrNull()
        assertTrue(failure is QishuiBusinessRejection)
        assertEquals("汽水音乐未能确认这首歌的红心状态，请在音乐库刷新收藏歌曲", failure?.message)
        val unavailable = assertThrows(QishuiBusinessRejection::class.java) { runBlocking {
            applyQishuiFavorite(QishuiFavoriteAction.LIKE, false, { error("remote detail") }) { error("unexpected write") }
        } }
        assertEquals(failure?.message, unavailable.message)
        assertThrows(CancellationException::class.java) { runBlocking {
            applyQishuiFavorite(QishuiFavoriteAction.LIKE, false, { throw CancellationException("switched") }) { error("unexpected write") }
        } }
        assertEquals(known, previous.confirmed)
        assertEquals(true, previous.lookup("QISHUI:1"))
        assertEquals(true, previous.lookup("QISHUI:2"))
        previous.bind("")
        previous.bind("101")
        assertFalse(observations.accept(previous, partial, now = 4))
        assertNull(previous.lookup("QISHUI:1"))
    }

    @Test fun verifiedReadRefusalsKeepTheirStatusAndNeverIssueAWrite() {
        var writes = 0
        for (cause in listOf(QishuiBusinessRejection.declined(71), MetadataResponseException(403, "raw remote body"),
            MetadataResponseException(401, "raw remote body"), MetadataResponseException(429, "raw remote body"))) {
            val rejected = assertThrows(QishuiBusinessRejection::class.java) { runBlocking {
                applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, true, { throw cause }) { writes++ }
            } }
            if (cause is QishuiBusinessRejection) assertEquals(cause, rejected)
            else assertTrue(rejected.message.orEmpty().contains("HTTP ${(cause as MetadataResponseException).statusCode}"))
            assertFalse(rejected.message.orEmpty().contains("raw remote body"))
        }
        assertEquals(0, writes)
    }

    @Test fun emptyCollectionsCanConfirmAbsenceButIncompletePagesCannot() {
        runBlocking {
            val empty = readQishuiFavorites { root("""{"data":{"media_list":[],"total_count":0}}""") }
            assertEquals(false, empty.liked("42"))
        }
        val malformed = listOf(
            """{"status_code":0,"data":{}}""",
            """{"data":{"media_list":null,"has_more":false}}""",
            """{"data":{"media_list":[],"has_more":"unknown"}}""",
            """{"data":{"media_list":[],"has_more":true}}""",
            """{"data":{"media_list":[],"has_more":true,"cursor":true}}""",
            """{"data":{"media_list":[],"total":1,"has_more":false}}""",
            """{"data":{"media_list":[{"type":"track","id":"42"}],"total":0}}""",
            """{"data":{"media_list":[{"type":"track","id":"42"}]}}""",
            """{"status_code":0,"data":{"error_code":7,"media_list":[],"has_more":false}}""",
        )
        malformed.forEach { raw ->
            assertThrows(IllegalStateException::class.java) { runBlocking { readQishuiFavorites { root(raw) } } }
        }
        val first = root("""{"media_list":[{"type":"track","id":"41"}],"has_more":true,"next_cursor":"next","total":2}""")
        for (last in listOf(
            """{"media_list":[],"has_more":true,"next_cursor":"next"}""",
            """{"media_list":[],"has_more":false,"total":1}""",
            """{"media_list":[],"has_more":false}""",
            """{"status_code":5,"media_list":[],"has_more":false}""",
        )) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { readQishuiFavorites { if (it.isEmpty()) first else root(last) } }
            }
        }
    }

    @Test fun interactiveActionsFlipInOrderAndExplicitTargetsAreIdempotent() = runBlocking {
        var known: Boolean? = null
        var reads = 0
        val writes = mutableListOf<Boolean>()
        var remote = true
        suspend fun action(type: QishuiFavoriteAction): Boolean = applyQishuiFavorite(type, known, {
            reads++
            remote
        }) { target ->
            writes.add(target)
            remote = target
        }.also { known = it }
        assertTrue(action(QishuiFavoriteAction.READ))
        assertTrue(action(QishuiFavoriteAction.READ))
        assertEquals(1, reads)
        assertTrue(writes.isEmpty())
        assertFalse(action(QishuiFavoriteAction.TOGGLE))
        assertTrue(action(QishuiFavoriteAction.TOGGLE))
        assertTrue(action(QishuiFavoriteAction.LIKE))
        assertFalse(action(QishuiFavoriteAction.UNLIKE))
        assertFalse(action(QishuiFavoriteAction.UNLIKE))
        remote = true // Another client liked the track after the last read.
        assertFalse(action(QishuiFavoriteAction.UNLIKE))
        assertEquals(7, reads)
        assertEquals(listOf(false, true, false, false), writes)
    }

    @Test fun ambiguousReceiptExpiresTheCheckAndTheNextExplicitUnlikeReadsBeforeWriting() = runBlocking {
        var time = 1L
        val recent = RecentAccessIndex<String>(32, 30_000L) { time }
        val checks = QishuiFavoriteChecks(recent, "login-A")
        val newLogin = QishuiFavoriteChecks(recent, "login-B")
        checks.recordRead(QishuiFavoriteCollection(setOf("42"), true))
        assertTrue(checks.isRecent("43"))
        assertFalse(newLogin.isRecent("42"))
        val ledger = FavoriteStateLedger().apply { bind("101") }
        val lease = ledger.beginRead()
        val liked = readQishuiFavorites { root("""{"media_list":[{"type":"track","id":"42"}],"has_more":false}""") }
        assertTrue(liked.accept(ledger, lease, time))
        ledger.endRead(lease)
        val mutation = ledger.beginMutation("QISHUI:42", false, showPending = false)
        assertEquals(true, ledger.lookup("QISHUI:42"))
        val confirmed = runCatching { requireQishuiWriteSuccess(root("""{"data":{}}""")) }.isSuccess
        assertFalse(confirmed)
        ledger.finishMutation(mutation, confirmed, ++time)
        checks.finishWrite("42", confirmed)
        assertFalse(checks.isRecent("42"))
        assertFalse(checks.isRecent("43"))
        assertEquals(true, ledger.lookup("QISHUI:42"))
        var reads = 0
        val updated = applyQishuiFavorite(QishuiFavoriteAction.UNLIKE, ledger.lookup("QISHUI:42").takeIf { checks.isRecent("42") }, {
            reads++
            readQishuiFavorites { root("""{"media_list":[],"has_more":false}""") }.liked("42")
        }) { error("read already confirmed the unlike") }
        assertFalse(updated)
        assertEquals(1, reads)
        checks.finishWrite("42", confirmed = true)
        assertTrue(checks.isRecent("42"))
        assertFalse(checks.isRecent("43"))
        time += 30_000L
        assertFalse(checks.isRecent("42"))
    }

    @Test fun freshPartialMembershipSupersedesAnOldAbsenceAndKeepsNewerWrites() {
        val ledger = FavoriteStateLedger().apply { bind("101") }
        val recent = RecentAccessIndex<String>(32, 30_000L) { 1L }
        val checks = QishuiFavoriteChecks(recent, "login-A")
        val other = QishuiFavoriteChecks(recent, "login-B")
        other.finishWrite("another", true)
        val full = ledger.beginRead()
        val all = QishuiFavoriteCollection(setOf("old"), true)
        assertTrue(all.accept(ledger, full, 1))
        checks.recordRead(all)
        ledger.endRead(full)
        assertEquals(false, ledger.lookup("QISHUI:new"))
        checks.finishWrite("old", true)
        val partial = ledger.beginRead()
        val seen = QishuiFavoriteCollection(setOf("new", "second"), false)
        assertTrue(seen.accept(ledger, partial, 2))
        checks.recordRead(seen)
        ledger.endRead(partial)
        assertEquals(true, ledger.lookup("QISHUI:new"))
        assertEquals(true, ledger.lookup("QISHUI:old"))
        assertNull(ledger.lookup("QISHUI:absent"))
        assertTrue(checks.isRecent("new"))
        assertTrue(checks.isRecent("second"))
        assertFalse(checks.isRecent("old"))
        assertFalse(checks.isRecent("absent"))
        val earlier = ledger.beginRead()
        val change = ledger.beginMutation("QISHUI:new", false, showPending = false)
        assertTrue(ledger.finishMutation(change, success = true, now = 3))
        assertTrue(seen.accept(ledger, earlier, 4))
        assertEquals(false, ledger.lookup("QISHUI:new"))
        ledger.endRead(earlier)
        checks.recordRead(null)
        assertFalse(checks.isRecent("new"))
        assertTrue(other.isRecent("another"))
    }

    @Test fun writesRequirePositiveBusinessAcknowledgementAndRejectContradictoryReceipts() {
        requireQishuiWriteSuccess(root("""{"status_code":0,"data":null}"""))
        requireQishuiWriteSuccess(root("""{"BaseResp":{"StatusCode":0}}"""))
        for (raw in listOf(
            "{}", """{"data":{"id":"42"}}""", """{"status_code":1}""", """{"status_code":"unknown"}""",
            """{"status_code":0,"data":{"error_code":9}}""", """{"success":true,"BaseResp":{"StatusCode":8}}""",
            """{"status_code":0,"data":false}""", """{"status_code":0,"data":{"success":false}}""",
            """{"status_code":0,"error":"denied"}""",
        )) assertThrows(IllegalStateException::class.java) { requireQishuiWriteSuccess(root(raw)) }
    }

    @Test fun pagedDirectoryPreservesArtworkCountAndOnlyConfirmedOwnership() = runBlocking {
        val cursors = mutableListOf<String>()
        val rows = readQishuiPlaylists("101") { cursor ->
            cursors.add(cursor)
            when (cursor) {
                "" -> root("""{"playlists":[{"playlist_id":"1","title":"自建","creator":{"id":"101"},"media_count":0,"cover":{"url_list":["not a url","//img.example/cover.jpg"]}},{"playlist":{"id":"2","name":"收藏","owner":{"user_id":"202","nickname":"乙"}},"is_collected":true}],"has_more":true,"cursor":"more"}""")
                "more" -> root("""{"data":{"playlists":[{"id":"3","name":"未知"},{"id":"4","name":"冲突","owner_id":"202","is_owner":true},{"id":"5","name":"其他创建者","creator_id":"202"}],"next_cursor":""}}""")
                else -> error("Unexpected cursor")
            }
        }
        assertEquals(listOf("", "more"), cursors)
        assertEquals(listOf("1", "2", "3", "4", "5"), rows.map { it.id })
        assertEquals(listOf(QishuiPlaylistOwnership.OWNED, QishuiPlaylistOwnership.COLLECTED,
            QishuiPlaylistOwnership.UNKNOWN, QishuiPlaylistOwnership.UNKNOWN, QishuiPlaylistOwnership.UNKNOWN), rows.map { it.qishuiOwnership })
        assertEquals(listOf(true, false, false, false, false), rows.map { it.owned })
        assertTrue(rows.none { it.writable || it.favorite })
        assertEquals("https://img.example/cover.jpg", rows.first().artworkUrl)
        assertEquals(0, rows.first().trackCount)
        assertEquals(-1, rows[1].trackCount)
        assertEquals("乙", rows[1].creatorName)
    }

    @Test fun directoryRequiresAValidArrayAndCompletePagesBeforeItCanReplaceThePreviousList() {
        val cached = listOf(PlatformPlaylist(MusicSource.QISHUI, "1", "旧目录"))
        for (last in listOf(
            """{"data":{"count":0}}""", """{"base_resp":{"status_code":4},"playlists":[]}""",
            """{"playlists":[{"id":"bad"}],"has_more":false}""", """{"playlists":{},"has_more":false}""",
            """{"playlists":[{"id":"2","name":"同步中"}],"has_more":false}""",
        )) {
            var displayed = cached
            assertThrows(IllegalStateException::class.java) {
                runBlocking { displayed = readQishuiPlaylists("101") { cursor ->
                    if (cursor.isEmpty()) root("""{"playlists":[{"id":"2","name":"同步中"}],"has_more":true,"next_cursor":"next"}""") else root(last)
                } }
            }
            assertEquals(cached, displayed)
        }
        assertTrue(runBlocking { readQishuiPlaylists("101") { root("""{"data":{"playlists":[],"has_more":false}}""") } }.isEmpty())
        val restored = cached.single().bindQishuiDirectory("verified-login")
        assertEquals(QishuiPlaylistOwnership.UNKNOWN, restored.qishuiOwnership)
        assertEquals(-1, restored.trackCount)
        assertEquals("verified-login", restored.platformData[QISHUI_DIRECTORY_GENERATION])
        assertFalse(restored.owned)
        assertFalse(restored.writable)
    }
}
