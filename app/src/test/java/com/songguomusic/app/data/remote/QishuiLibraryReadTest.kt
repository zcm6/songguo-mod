package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.model.MusicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiLibraryReadTest {
    private fun response(raw: String) = Json.parseToJsonElement(raw).jsonObject

    private suspend fun nativeLikes(count: Int? = null): PlatformPlaylist {
        val countField = count?.let { ",\"count_tracks\":$it" }.orEmpty()
        val directory = readQishuiDirectory("42") { response("""{"playlists":[
            {"id":"100","public_title":"红心","owner":{"id":"42","public_name":"自己"},"type":1$countField}]}""") }
        return qishuiLikedPlaylist(directory.rows, "42").bindQishuiDirectory("g", "42")
    }

    @Test fun nativeDirectoryUsesSessionOwnerAndTypeAndStopsAtPcTerminalCursor() = runBlocking {
        val calls = mutableListOf<String>()
        val rows = readQishuiDirectory("42") { cursor ->
            calls += cursor
            response("""{"playlists":[
                {"id":"100","type":1,"public_title":"心","owner":{"id":"42","public_name":"本人"}},
                {"id":"101","type":4,"title":"抖音","owner":{"id":"42"}},
                {"id":"102","type":11,"title":"我的","owner":{"id":"42"},"count_tracks":0,"resource_cnt":{"track_cnt":3}},
                {"id":"103","type":1,"title":"同名红心","owner":{"id":"7"},"state":{"is_collected":true}},
                {"id":"104","type":42,"title":"其他","owner":{"id":"42"}}],"next_cursor":"terminal"}""")
        }.rows
        assertEquals(listOf(""), calls)
        val liked = qishuiLikedPlaylist(rows, "42")
        assertEquals(QISHUI_LIKED_VIEW_ID, liked.id)
        assertEquals("100", liked.qishuiNativePlaylistId)
        assertEquals("本人", liked.creatorName)
        assertEquals(3, rows.single { it.id == "102" }.trackCount)
        assertEquals(QishuiPlaylistOwnership.COLLECTED, rows.single { it.id == "103" }.qishuiOwnership)
        assertEquals(QishuiPlaylistOwnership.UNKNOWN, rows.single { it.id == "104" }.qishuiOwnership)
        assertFalse(rows.single { it.id == "101" }.favorite)
        assertThrows(IllegalStateException::class.java) { qishuiLikedPlaylist(rows, "7") }
        val conflict = readQishuiDirectory("42") { response("""{"playlists":[{"id":"1","title":"甲","type":1,"owner":{"id":"42"}},
            {"id":"2","title":"乙","type":1,"owner":{"id":"42"}}]}""") }
        assertNotNull(conflict.warning)
        assertThrows(IllegalStateException::class.java) { qishuiLikedPlaylist(conflict.rows, "42") }
        Unit
    }

    @Test fun onlyTheObservedUnambiguousHeartDirectoryCanSurviveUnrelatedRowErrors() = runBlocking {
        val previous = listOf(readQishuiAccountPlaylist(nativeLikes(1)) {
            response("""{"playlist":{"id":"100"},"media_resources":[{"entity":{"track":{"id":"saved"}}}],"has_more":false}""")
        })
        val known = """{"id":"100","type":1,"title":"红心","owner":{"id":"42"}}"""
        suspend fun partial(other: String) = readQishuiDirectory("42") { response("""{"playlists":[$known,$other],"has_more":false}""") }
        val unrelated = partial("""{"type":2,"owner":{"id":"42"}}""")
        assertNotNull(unrelated.warning)
        assertFalse(unrelated.usedPreviousRows(unrelated.retainingDirectoryRows(emptyList())))
        assertTrue(unrelated.usedPreviousRows(unrelated.retainingDirectoryRows(previous)))
        assertEquals("100", qishuiLikedPlaylist(unrelated.retainingDirectoryRows(previous), "42").qishuiNativePlaylistId)
        val missingPage = readQishuiDirectory("42") { cursor ->
            if (cursor.isEmpty()) response("""{"playlists":[$known],"has_more":true,"next_cursor":"2"}""") else error("续页未能读取")
        }
        val conflict = partial("""{"id":"101","type":1,"title":"另一个","owner":{"id":"42"}}""")
        for (read in listOf(missingPage, conflict, partial("""{"type":1}"""), partial("""{}"""))) {
            val retained = read.retainingDirectoryRows(previous)
            val row = retained.single { it.favorite }
            assertEquals(listOf("saved"), row.qishuiTracks?.map { it.remoteId })
            assertNull(row.qishuiFavoriteObservation().liked("saved"))
            val failed = assertThrows(QishuiBusinessRejection::class.java) { qishuiLikedPlaylist(retained, "42") }
            assertTrue(failed.message.orEmpty().contains("在音乐库刷新歌单目录"))
        }
        val empty = readQishuiDirectory("42") { response("""{"playlists":[]}""") }
        assertTrue(empty.retainingDirectoryRows(previous).isEmpty())
    }

    @Test fun ordinaryDirectoryRowOpensItsOwnNativeDetailAndRefreshReplacesTheOldOrder() = runBlocking {
        val requests = mutableListOf<Pair<String, Map<String, String>>>()
        var emptied = false
        val reader = QishuiAccountPlaylists("42", "g") { path, query ->
            requests += path to query
            when (path) {
                "/luna/pc/me/playlist" -> response("""{"playlists":[
                    {"id":"100","type":1,"title":"红心","owner":{"id":"42"}},
                    {"id":"101","type":3,"title":"自建","owner":{"id":"42"},"count_tracks":1,"tracks":[{"id":"9","name":"旧节选"}]}]}""")
                "/luna/pc/playlist/detail" -> {
                    assertEquals("101", query["playlist_id"])
                    assertEquals("100", query["count"])
                    when {
                        emptied -> response("""{"playlist":{"id":"101"},"media_resources":[],"has_more":false}""")
                        query["cursor"] == "" -> response("""{"playlist":{"id":"101","public_title":"云端名称","count_tracks":6,"owner":{"id":"42","nickname":"创建者"}},
                            "media_resources":[{"type":"track","entity":{"track":{"id":"11","name":"甲"},"track_wrapper":null}}],"has_more":true,"next_cursor":"page+/="}""")
                        query["cursor"] == "page+/=" -> response("""{"media_resources":[{"entity":{"track_wrapper":{"track":{"id":"12","name":"乙"}}}}],"has_more":false}""")
                        else -> error("unexpected cursor")
                    }
                }
                else -> error("unexpected path")
            }
        }
        suspend fun find(cached: List<PlatformPlaylist>, force: Boolean) = requireNotNull(resolveQishuiLibraryItem(
            "101", "42", "g", cached, emptyList(), force, loadDirectory = { reader.directory().rows },
            loadCollection = { error("普通歌单详情不依赖其他收藏分区") }))
        val row = find(emptyList(), false)
        assertTrue(row.owned)
        assertFalse(row.favorite)
        assertEquals(listOf("9"), row.qishuiTracks?.map { it.remoteId })
        assertNull(availableQishuiPlaylistSongs(row, null, false))
        val detail = reader.detail(row)
        assertEquals("云端名称", detail.name)
        assertEquals("创建者", detail.creatorName)
        assertEquals(listOf("11", "12"), detail.qishuiTracks?.map { it.remoteId })
        assertEquals(2, detail.trackCount)
        assertNull(detail.qishuiTrackListNote)
        val cached = CachedPlatformSongs(10, detail to requireNotNull(detail.qishuiTracks), "42", qishuiDirectoryRow = row)
        assertEquals(cached.value, availableQishuiPlaylistSongs(row, cached, false, now = 11))
        assertNull(availableQishuiPlaylistSongs(row, cached, true, now = 11))
        assertNull(availableQishuiPlaylistSongs(row, cached.copy(accountId = "another"), false, now = 11))
        assertNull(availableQishuiPlaylistSongs(row, cached, false, now = 700_000))
        emptied = true
        val refreshed = reader.detail(find(listOf(row), true).copy(qishuiTracks = detail.qishuiTracks))
        assertEquals(0, refreshed.trackCount)
        assertTrue(requireNotNull(refreshed.qishuiTracks).isEmpty())
        assertNull(refreshed.qishuiTrackListNote)
        assertEquals(listOf("", "", "page+/=", "", ""), requests.map { it.second["cursor"] })
        assertEquals(listOf("50", "100", "100", "50", "100"), requests.map { it.second["count"] })
        assertThrows(CancellationException::class.java) { runBlocking { reader.detail(row.bindQishuiDirectory("new", "42")) } }
        assertEquals(5, requests.size)
    }

    @Test fun optionalDirectoryCountsKeepNamedOrdinaryPlaylistsAndEmbeddedZeroStillOpens() = runBlocking {
        val directory = readQishuiDirectory("42") { response("""{"playlists":[
            {"id":"101","type":2,"title":"自建","count_tracks":"bad","owner":{"id":"42"}},
            {"id":"102","type":11,"public_title":"我的另一张","count_tracks":0,"tracks":[],"owner":{"id":"42"}},
            {"id":"103","type":4,"title":"抖音","owner":{"id":"42"}}]}""") }
        assertNull(directory.warning)
        assertEquals(listOf("101", "102", "103"), directory.rows.map { it.qishuiNativePlaylistId })
        assertEquals(-1, directory.rows.first().trackCount)
        val zero = directory.rows[1].bindQishuiDirectory("g", "42")
        assertNull(availableQishuiPlaylistSongs(zero, null, false))
        assertEquals(1, readQishuiAccountPlaylist(zero) { response("""{"playlist":{"id":"102"},"media_resources":[{"entity":{"track":{"id":"7"}}}],"has_more":false}""") }.trackCount)
        val album = readQishuiLibraryCollection("42", entitiesOnly = true) { response("""{"mixed_collections":[{"item_type":"album","album":{"id":"9","name":"碟","count_tracks":0}}]}""") }.rows.single()
            .bindQishuiDirectory("g", "42")
        val saved = resolveQishuiLibraryItem(album.id, "42", "g", emptyList(), emptyList(), true,
            loadDirectory = { error("专辑不走歌单目录") }, loadCollection = { listOf(album) })
        assertEquals(album, saved)
        assertNull(album.qishuiNativePlaylistId)
        assertTrue(requireNotNull(availableQishuiPlaylistSongs(album, null, true)).second.isEmpty())
    }

    @Test fun staleSeedsAndVideosCannotConfirmAHeartButAnIdentifiedTerminalReadCan() = runBlocking {
        val row = nativeLikes(2)
        val earlier = readQishuiAccountPlaylist(row) { response("""{"playlist":{"id":"100"},"media_resources":[
            {"entity":{"track":{"id":"8"}}},{"entity":{"track":{"id":"9","album":{"id":"3","name":"旧专辑"}}}}],"has_more":false}""") }
        val partial = readQishuiAccountPlaylist(earlier) { cursor ->
            if (cursor.isEmpty()) response("""{"media_resources":[{"entity":{"track":{"id":"7"}}}],"has_more":true,"next_cursor":"next"}""")
            else error("续页失败")
        }
        assertEquals(listOf("7", "8", "9"), partial.qishuiTracks?.map { it.remoteId })
        assertEquals(true, partial.qishuiFavoriteObservation().liked("7"))
        assertNull(partial.qishuiFavoriteObservation().liked("9"))
        assertNull(partial.qishuiFavoriteObservation().liked("6"))
        val onlyVideo = readQishuiAccountPlaylist(row) { response("""{"media_resources":[{"type":"video","entity":{"video":{"id":"6"}}},{"entity":{"track":{"id":"7"}}}],"has_more":false}""") }
        assertNull(onlyVideo.qishuiFavoriteObservation().liked("9"))
        val empty = readQishuiAccountPlaylist(earlier) { response("""{"playlist":{"playlist_id":"100","owner":{"id":"42"}},"media_resources":[],"has_more":false}""") }
        assertEquals(false, empty.qishuiFavoriteObservation().liked("9"))
        val mixedCounts = readQishuiAccountPlaylist(row) { response("""{"playlist":{"id":"100","count_tracks":3,"resource_cnt":{"track_cnt":1}},
            "media_resources":[{"entity":{"track":{"id":"7"}}}],"has_more":false}""") }
        assertEquals(true, mixedCounts.qishuiFavoriteObservation().liked("7"))
        assertEquals(false, mixedCounts.qishuiFavoriteObservation().liked("9"))
        assertThrows(IllegalStateException::class.java) { runBlocking {
            readQishuiAccountPlaylist(row) { response("""{"playlist":{"id":"100","playlist_id":"different"},"media_resources":[],"has_more":false}""") }
        } }
        val replacement = readQishuiDirectory("42") { response("""{"playlists":[{"id":"200","type":1,"title":"新红心歌单","owner":{"id":"42"}}]}""") }
            .rows.single().bindQishuiDirectory("g", "42")
        assertEquals(replacement, mergeQishuiLibraryRows(listOf(replacement), listOf(earlier)).single())
        val newPartial = readQishuiAccountPlaylist(replacement) { cursor ->
            if (cursor.isEmpty()) response("""{"playlist":{"id":"200"},"media_resources":[{"entity":{"track":{"id":"10"}}}],"has_more":true,"next_cursor":"next"}""")
            else error("续页失败")
        }
        val previousRows = replaceQishuiLikedDetails(emptyList(), earlier)
        assertTrue(previousRows.any { it.name == "旧专辑" && it.qishuiFromLikedTracks })
        val refreshedRows = replaceQishuiLikedDetails(previousRows, newPartial)
        assertFalse(refreshedRows.any { it.name == "旧专辑" })
        val retained = refreshedRows.single { it.favorite }
        assertEquals(listOf("10"), retained.qishuiTracks?.map { it.remoteId })
        assertNull(retained.qishuiFavoriteObservation().liked("9"))
    }

    @Test fun heartWritesReadBackOnceAfterAmbiguousDeliveryAndHonorExplicitRejection() = runBlocking {
        val row = nativeLikes(1)
        val detail = readQishuiAccountPlaylist(row) { response("""{"playlist":{"id":"100"},"media_resources":[{"entity":{"track":{"id":"9"}}}],"has_more":false}""") }
        val retainedOnly = readQishuiAccountPlaylist(detail) { error("详情暂不可用") }
        var writes = 0
        var reads = 0
        suspend fun change(receipt: String?, result: PlatformPlaylist): PlatformPlaylist = confirmQishuiFavoriteWrite("9", true, write = {
            writes++
            if (receipt == null) throw java.io.IOException("连接中断") else response(receipt)
        }, read = { reads++; result })
        assertEquals(detail, change(null, detail))
        assertEquals(1, writes)
        assertEquals(1, reads)
        val unknown = assertThrows(QishuiBusinessRejection::class.java) { runBlocking { change(null, retainedOnly) } }
        assertEquals("汽水红心操作结果未确认，请在音乐库刷新收藏歌曲", unknown.message)
        val accepted = assertThrows(QishuiBusinessRejection::class.java) { runBlocking { change("""{"status_code":0}""", retainedOnly) } }
        assertEquals("汽水已接收请求，红心更改尚未确认，请在音乐库刷新收藏歌曲", accepted.message)
        val rejected = assertThrows(QishuiBusinessRejection::class.java) { runBlocking {
            change("""{"status":"invalid","message":"remote detail","status_info":{"status_code":403}}""", detail)
        } }
        assertEquals("汽水音乐未接受该请求（业务码 403）", rejected.message)
        assertEquals(4, writes)
        assertEquals(3, reads)
        val badRead = assertThrows(QishuiBusinessRejection::class.java) { runBlocking {
            confirmQishuiFavoriteWrite("9", true, write = { writes++; response("{}") }, read = { reads++; error("remote detail") })
        } }
        assertEquals(unknown.message, badRead.message)
        val http = assertThrows(QishuiBusinessRejection::class.java) { runBlocking {
            confirmQishuiFavoriteWrite("9", true, write = { writes++; throw QishuiBusinessRejection.httpDenied(403) }, read = { reads++; detail })
        } }
        assertEquals("汽水音乐未授权本次红心操作（HTTP 403）", http.message)
        assertThrows(CancellationException::class.java) { runBlocking {
            confirmQishuiFavoriteWrite("9", true, write = { writes++; null }, read = { reads++; throw CancellationException("账号已切换") })
        } }
        assertEquals(7, writes)
        assertEquals(5, reads)
    }

    @Test fun authenticatedDetailPagesReadBothTrackEnvelopesAndNativeUnits() = runBlocking {
        val calls = mutableListOf<String>()
        val detail = readQishuiAccountPlaylist(nativeLikes(2)) { cursor ->
            calls += cursor
            if (cursor.isEmpty()) response("""{"playlist":{"id":"100","type":1,"owner":{"id":"42"}},"media_resources":[
                {"type":"track","entity":{"track":{"id":"1","name":"甲","duration":234567,"album":{"id":"3","name":"碟","release_date":1446739200},
                 "artists":[{"id":"4","name":"艺人","url_avatar":{"urls":["https://p6.example/img/"],"uri":"bucket/pic","template_prefix":"tpl"}}]}}},
                {"type":"video","entity":{"video":{"id":"v"}}}],"has_more":true,"next_cursor":"p+/="}""")
            else response("""{"media_resources":[{"type":"track","entity":{"track_wrapper":{"track":{"id":"2","name":"乙"}}}}],"has_more":false}""")
        }
        assertEquals(listOf("", "p+/="), calls)
        assertEquals(listOf("1", "2"), detail.qishuiTracks?.map { it.remoteId })
        val song = requireNotNull(detail.qishuiTracks).first()
        assertEquals(234567L, song.durationMs)
        assertEquals("2015-11-06", song.catalogAlbum?.releaseDate)
        assertTrue(song.catalogArtists.single().artworkUrl.orEmpty().startsWith("https://p6.example/img/bucket/pic~tpl-"))
        assertEquals("https://p3.example/complete.jpg?token=original", qishuiArtwork(response("""{"urls":["https://p6.example/img/","https://p3.example/complete.jpg?token=original"],"uri":"bucket/old","template_prefix":"tpl"}""")))
        val partialCredits = requireNotNull(qishuiAccountSong(response("""{"id":"1","name":"合唱","artists":[{"id":"4","name":"甲"},{"id":"invalid","name":"乙"}]}""")))
        assertEquals("甲 / 乙", partialCredits.artist)
        assertTrue(partialCredits.catalogArtists.isEmpty())
        assertTrue(detail.qishuiFavoriteObservation().allItemsRecognized)
        assertEquals(false, detail.qishuiFavoriteObservation().liked("absent"))
    }

    @Test fun nativeLikedDetailRequiresValidIdentityProgressAndEmptyEvidence() = runBlocking {
        val row = nativeLikes()
        val empty = readQishuiAccountPlaylist(row) { response("""{"playlist":{"playlist_id":"100"},"next_cursor":"0"}""") }
        assertEquals(0, empty.trackCount)
        assertEquals(false, empty.qishuiFavoriteObservation().liked("absent"))
        for (body in listOf("""{"playlist":{"id":"wrong"},"has_more":false}""",
            """{"playlist":{"id":"100","owner":{"id":"another"}},"has_more":false}""",
            """{"playlist":{"id":"100","type":4},"has_more":false}""", """{"status_info":{}}""")) {
            assertThrows(IllegalStateException::class.java) { runBlocking { readQishuiAccountPlaylist(row) { response(body) } } }
        }
        val partial = readQishuiAccountPlaylist(nativeLikes(3)) { cursor ->
            if (cursor.isEmpty()) response("""{"media_resources":[{"entity":{"track":{"id":"old"}}}],"has_more":true,"next_cursor":"page"}""")
            else response("""{"media_resources":[{"entity":{"track":{"id":"new"}}}],"has_more":true,"next_cursor":"page"}""")
        }
        assertNotNull(partial.qishuiTrackListNote)
        assertEquals(true, partial.qishuiFavoriteObservation().liked("new"))
        assertNull(partial.qishuiFavoriteObservation().liked("absent"))
        val short = readQishuiAccountPlaylist(nativeLikes(3)) { response("""{"media_resources":[{"entity":{"track":{"id":"1"}}}],"has_more":false}""") }
        assertNull(short.qishuiFavoriteObservation().liked("absent"))
        val fallback = readQishuiAccountPlaylist(short) { error("服务暂不可用") }
        assertEquals(listOf("1"), fallback.qishuiTracks?.map { it.remoteId })
        assertNotNull(fallback.qishuiTrackListNote)
    }

    @Test fun missingResourcesNeedAnIdentifiedTerminalPageToConfirmRemoval() = runBlocking {
        suspend fun partialOrComplete(count: Int?, last: String, identifyFirst: Boolean = true): PlatformPlaylist {
            val row = nativeLikes(count)
            val header = if (identifyFirst) "\"playlist\":{\"id\":\"100\"}," else ""
            val cursors = mutableListOf<String>()
            val detail = readQishuiAccountPlaylist(row) { cursor ->
                cursors += cursor
                when (cursor) {
                    "" -> response("""{$header"media_resources":[{"entity":{"track":{"id":"7"}}}],"has_more":true,"next_cursor":"second"}""")
                    "second" -> response(last)
                    else -> error("unexpected page")
                }
            }
            assertEquals(listOf("", "second"), cursors)
            return detail
        }

        for (count in listOf(1, null)) {
            val partial = partialOrComplete(count, """{"status_info":{}}""")
            assertEquals(listOf("7"), partial.qishuiTracks?.map { it.remoteId })
            assertNotNull(partial.qishuiTrackListNote)
            assertEquals(true, partial.qishuiFavoriteObservation().liked("7"))
            assertNull(partial.qishuiFavoriteObservation().liked("9"))
            assertThrows(QishuiBusinessRejection::class.java) { runBlocking {
                confirmQishuiFavoriteWrite("9", false, write = { response("""{"status_code":0}""") }, read = { partial })
            } }
        }
        for (last in listOf("""{"status_info":{},"next_cursor":null}""",
            """{"status_info":{},"has_more":true,"next_cursor":0}""",
            """{"has_more":false,"next_cursor":"advancing"}""",
            """{"playlist":{"id":"other"},"has_more":false}""")) {
            assertNull(partialOrComplete(1, last).qishuiFavoriteObservation().liked("9"))
        }
        val anonymous = partialOrComplete(1, """{"has_more":false}""", identifyFirst = false)
        assertEquals(true, anonymous.qishuiFavoriteObservation().liked("7"))
        assertNull(anonymous.qishuiFavoriteObservation().liked("9"))
        val anonymousCount = readQishuiAccountPlaylist(nativeLikes(2)) { response("""{"playlist":{"count_tracks":0},"media_resources":[],"has_more":false}""") }
        assertNull(anonymousCount.qishuiFavoriteObservation().liked("9"))
        for (last in listOf("""{"has_more":false}""", """{"status_info":{},"next_cursor":0}""")) {
            val confirmed = partialOrComplete(1, last)
            assertFalse(requireNotNull(confirmed.qishuiFavoriteObservation().liked("9")))
            assertNull(confirmed.qishuiTrackListNote)
        }
        val declaredEmpty = readQishuiAccountPlaylist(nativeLikes()) { response("""{"playlist":{"id":"100","count_tracks":0}}""") }
        assertEquals(false, declaredEmpty.qishuiFavoriteObservation().liked("9"))
    }

    @Test fun savedEntitiesAndLikedTrackCreditsAreReadAndRemovedIndependently() = runBlocking {
        val liked = readQishuiAccountPlaylist(nativeLikes(1)) { response("""{"media_resources":[{"entity":{"track":{"id":"t","artists":[{"id":"4","name":"署名"}]}}}],"has_more":false}""") }
        val first = readQishuiAccountCollections("42", loadMixed = { response("""{"mixed_collections":[
            {"item_type":"album","album":{"id":"a","name":"收藏的碟","release_date":1446739200}},
            {"item_type":"playlist","playlist":{"id":"p","public_title":"收藏的单","owner":{"id":"7"},"state":{"is_collected":true}}}],"total_num":2}""") },
            loadArtists = { response("""{"artists":[{"id":"s","name":"收藏的艺人"}],"has_more":false}""") }, loadLiked = { liked })
        assertNull(first.warning)
        assertEquals(QishuiLibraryKind.entries.toSet(), first.confirmedKinds)
        assertEquals("p", first.rows.single { it.id == "p" }.qishuiNativePlaylistId)
        val album = first.rows.single { it.qishuiLibraryKind == QishuiLibraryKind.ALBUM }
        assertEquals("2015-11-06", album.platformData["releaseDate"])
        assertNull(album.qishuiNativePlaylistId)
        assertTrue(first.rows.single { it.id == "song-library:artist:4" }.qishuiFromLikedTracks)
        assertTrue(first.rows.single { it.id == "song-library:artist:s" }.qishuiInCollection)
        var requested = false
        assertThrows(IllegalStateException::class.java) { runBlocking { readQishuiAccountPlaylist(album) { requested = true; error("unexpected") } } }
        assertFalse(requested)
        val cleared = readQishuiAccountPlaylist(nativeLikes(0)) { response("""{"playlist":{"id":"100"},"media_resources":[],"has_more":false}""") }
        val later = readQishuiAccountCollections("42", loadMixed = { error("会话没有权限") },
            loadArtists = { response("""{"artists":[],"has_more":false}""") }, loadLiked = { cleared })
        assertTrue(later.warning.orEmpty().contains("会话没有权限"))
        val retained = later.retainingPartial(first.rows)
        assertTrue(retained.any { it.id == album.id })
        assertFalse(retained.any { it.qishuiLibraryKind == QishuiLibraryKind.ARTIST })
        assertEquals(false, retained.single { it.favorite }.qishuiFavoriteObservation().liked("t"))
        val missingLikes = readQishuiAccountCollections("42", loadMixed = { response("""{"status_info":{}}""") },
            loadArtists = { response("""{"artists":[]}""") }, loadLiked = { error("红心歌单未确认") })
        assertFalse(missingLikes.confirmedKinds.orEmpty().contains(QishuiLibraryKind.LIKED_TRACKS))
        assertTrue(missingLikes.rows.isEmpty())
        val previous = missingLikes.retainingPartial(first.rows).single { it.favorite }
        assertFalse(previous.qishuiFavoriteObservation().allItemsRecognized)
        assertNull(readQishuiFavorites { response("""{"mixed_collections":[],"has_more":false}""") }.liked("t"))
    }

    @Test fun savedEntityContinuationsKeepObservedAndCachedRowsUntilAnExplicitEnd() = runBlocking {
        val heart = readQishuiAccountPlaylist(nativeLikes(0)) {
            response("""{"playlist":{"id":"100","count_tracks":0}}""")
        }
        val previous = readQishuiAccountCollections("42",
            loadMixed = { response("""{"mixed_collections":[{"item_type":"playlist","playlist":{"id":"old","title":"旧单"}}]}""") },
            loadArtists = { response("""{"artists":[{"id":"9","name":"旧歌手"}]}""") }, loadLiked = { heart })
        suspend fun refresh(last: String) = readQishuiAccountCollections("42",
            loadMixed = { cursor -> if (cursor.isEmpty()) response("""{"mixed_collections":[{"item_type":"playlist","playlist":{"id":"seen","title":"本次歌单"}}],"has_more":true,"next_cursor":"next"}""") else response(last) },
            loadArtists = { cursor -> if (cursor.isEmpty()) response("""{"artists":[{"id":"8","name":"本次歌手"}],"has_more":true,"next_cursor":"next"}""") else response(last) },
            loadLiked = { heart })
        for (last in listOf("""{"status_info":{}}""", """{"status_code":0}""", """{"status_code":0,"next_cursor":null}""",
            """{"status_code":0,"has_more":false,"next_cursor":"further"}""")) {
            val partial = refresh(last)
            assertEquals(setOf(QishuiLibraryKind.LIKED_TRACKS), partial.confirmedKinds)
            assertTrue(partial.sectionWarnings.keys.containsAll(listOf(QishuiLibraryKind.PLAYLIST, QishuiLibraryKind.ARTIST)))
            val ids = partial.retainingPartial(previous.rows).map { it.id }
            assertTrue(ids.containsAll(listOf("old", "seen", "song-library:artist:8", "song-library:artist:9")))
        }
        for (last in listOf("""{"has_more":false}""", """{"next_cursor":"0"}""")) {
            val complete = refresh(last)
            assertNull(complete.warning)
            assertEquals(QishuiLibraryKind.entries.toSet(), complete.confirmedKinds)
            val ids = complete.retainingPartial(previous.rows).map { it.id }
            assertTrue("seen" in ids && "song-library:artist:8" in ids)
            assertFalse("old" in ids || "song-library:artist:9" in ids)
        }
        val firstEmpty = readQishuiAccountCollections("42", { response("""{"status_info":{}}""") },
            { response("""{"status_code":0}""") }, { heart })
        assertNull(firstEmpty.warning)
        assertEquals(QishuiLibraryKind.entries.toSet(), firstEmpty.confirmedKinds)
    }

    @Test fun detailCacheNeedsItsCurrentDirectoryRowAndCredentialGeneration() = runBlocking {
        val row = readQishuiDirectory("42") { response("""{"playlists":[{"id":"p","title":"我的","owner":{"id":"42"},"type":2}]}""") }
            .rows.single().bindQishuiDirectory("g", "42")
        val detail = readQishuiAccountPlaylist(row) { response("""{"playlist":{"id":"p"},"media_resources":[{"entity":{"track":{"id":"t"}}}],"has_more":false}""") }
        val cache = CachedPlatformSongs(10, detail to requireNotNull(detail.qishuiTracks), "42", qishuiDirectoryRow = row)
        val active = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true, userId = "42", credentialGeneration = "g")
        val done = MetadataRefreshState(updatedAtMs = 10)
        val otherSections = QishuiLibraryCollectionState("42", "g", refresh = done)
        assertEquals(listOf("t"), qishuiDetailSnapshot("p", active, listOf(row), done, otherSections, cache).value?.second?.map { it.remoteId })
        assertTrue(qishuiDetailSnapshot("p", active, listOf(row.copy(trackCount = 8)), done, otherSections, cache).value?.second.orEmpty().isEmpty())
        assertNull(qishuiDetailSnapshot("p", active.copy(credentialGeneration = "new"), listOf(row), done, otherSections, cache).value)
        val removed = qishuiDetailSnapshot("p", active, emptyList(), done, otherSections, cache)
        assertNull(removed.value)
        assertEquals("g", removed.confirmedAbsentGeneration)
    }

    @Test fun accountRequestPreservesOpaqueCursorAndUsesOnlyDirectoryParameters() {
        val url = qishuiAccountUrl("/luna/pc/me/playlist", mapOf("aid" to "386088", "version_code" to "30020100", "cursor" to "p+/=& next", "count" to "50"))
        assertEquals("https", url.scheme)
        assertEquals("api.qishui.com", url.host)
        assertEquals("/luna/pc/me/playlist", url.encodedPath)
        assertEquals(setOf("aid", "version_code", "cursor", "count"), url.queryParameterNames)
        assertEquals("p+/=& next", url.queryParameter("cursor"))
        val mixed = qishuiAccountUrl("/luna/pc/me/collection/mixed", mapOf("count" to "50"), listOf("album", "playlist"))
        assertEquals(listOf("album", "playlist"), mixed.queryParameterValues("item_types"))
    }

    @Test fun directoryIdentityRequiresTheProfilesUserIdAndLegacyProfilesCanStillBeRead() {
        val login = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true, credentialGeneration = "g")
        val profile = parseQishuiProfile(response("""{"data":{"me":{"user":{"user_id":"42","nickname":"甲"}}}}"""), "g")
        assertTrue(requireNotNull(profile.applyTo(login)).qishuiDirectoryIdVerified)
        for (body in listOf("""{"data":{"id":"request"}}""", """{"data":{"user":{"sec_uid":"s","open_id":"o"}}}""")) {
            assertThrows(IllegalStateException::class.java) { parseQishuiProfile(response(body), "g") }
        }
        val old = Json.decodeFromString(QishuiProfile.serializer(), """{"generation":"g","userId":"old-open-id","nickname":"甲"}""")
        val restored = requireNotNull(old.applyTo(login))
        assertFalse(restored.qishuiDirectoryIdVerified)
        assertEquals("", restored.userId)
        assertEquals("甲", restored.nickname)
        assertNull(old.applyTo(login.copy(credentialGeneration = "later")))
        val identified = requireNotNull(profile.applyTo(restored))
        assertEquals("42", identified.userId)
        assertTrue(identified.qishuiDirectoryIdVerified)
        assertNull(profile.applyTo(identified.copy(userId = "another-verified-user")))
    }

    @Test fun mixedPagesPreserveTrackIdsCollaboratorsAndSeparateCollectionsFromSongCredits() = runBlocking {
        val cursors = mutableListOf<String>()
        val mixed = readQishuiLibraryCollection("42") { cursor ->
            cursors += cursor
            if (cursor.isEmpty()) response("""{"data":{"media_list":[
                {"media":{"track_wrapper":{"track":{"id":"t","name":"曲","duration_ms":3100,
                 "album":{"id":"a","name":"碟"},"artists":[{"id":"s","name":"乙"},{"id":"other","name":"丙"}]}}}},
                {"type":"track","id":"wrapper-id","media_id":"id-only"}],"has_more":1,"next_cursor":"p+","total":5}}""")
            else response("""{"data":{"media_list":[{"type":"artist","id":"s","name":"乙"},
                {"type":"album","id":"other-album","name":"另一张"},{"type":"playlist","playlist_id":"p","name":"合辑"}],
                "has_more":false,"total_count":5}}""")
        }
        assertEquals(listOf("", "p+"), cursors)
        assertNull(mixed.warning)
        val liked = mixed.rows.single { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }
        val songs = requireNotNull(liked.qishuiTracks)
        assertEquals(listOf("t", "id-only"), songs.map { it.remoteId })
        assertEquals(searchStableId("QISHUI:t"), songs.first().id)
        assertEquals("乙 / 丙", songs.first().artist)
        assertEquals(3100L, songs.first().durationMs)
        assertEquals("曲名暂未获取（id-only）", songs.last().title)
        assertTrue(songs.all { it.source == MusicSource.QISHUI && it.remoteStreamUrl == null })
        val credited = mixed.rows.single { it.name == "碟" }
        assertTrue(credited.qishuiFromLikedTracks)
        assertFalse(credited.qishuiInCollection)
        val collectedArtist = mixed.rows.single { it.name == "乙" }
        assertTrue(collectedArtist.qishuiInCollection)
        assertFalse(collectedArtist.qishuiFromLikedTracks)
        assertEquals(listOf("t"), collectedArtist.qishuiTracks?.map { it.remoteId })
        assertTrue(collectedArtist.qishuiTrackListNote.orEmpty().contains("收藏歌曲"))
        assertEquals(-1, collectedArtist.trackCount)
        assertTrue(mixed.rows.single { it.name == "丙" }.qishuiFromLikedTracks)
        val album = mixed.rows.single { it.name == "另一张" }
        assertTrue(album.qishuiInCollection)
        assertFalse(album.qishuiTrackListAvailable)
        assertEquals(QishuiPlaylistOwnership.COLLECTED, mixed.rows.single { it.id == "p" }.qishuiOwnership)
    }

    @Test fun trackCountAndAnEmbeddedListRetainDifferentLevelsOfEvidence() = runBlocking {
        val rows = readQishuiDirectory("42") { response("""{"playlists":[
            {"id":"unknown","name":"未知"},{"id":"zero","name":"空","track_count":0},
            {"id":"partial","name":"节选","track_count":6,"tracks":[{"id":"t","name":"甲"}]},
            {"id":"bad","name":"无效明细","track_count":0,"tracks":{}},
            {"id":"flag","name":"无效结束标记","track_count":1,"tracks":[{"id":"t"}],"has_more":"?"},
            {"id":"under","name":"曲数过少","track_count":1,"tracks":[{"id":"t"},{"id":"u"}]},
            {"playlist":{"id":"full","name":"两首","track_count":2},"tracks":[{"track_id":"a"},{"track_id":"b"}]}],
            "has_more":false}""") }.rows.associateBy { it.id }
        assertFalse(rows.getValue("unknown").qishuiTrackListAvailable)
        assertEquals(-1, rows.getValue("unknown").trackCount)
        assertNotNull(rows.getValue("unknown").qishuiTrackListNote)
        assertTrue(rows.getValue("zero").qishuiTrackListAvailable)
        assertNull(rows.getValue("zero").qishuiTrackListNote)
        assertEquals(6, rows.getValue("partial").trackCount)
        assertEquals(listOf("t"), rows.getValue("partial").qishuiTracks?.map { it.remoteId })
        assertNotNull(rows.getValue("partial").qishuiTrackListNote)
        assertEquals(-1, rows.getValue("bad").trackCount)
        assertFalse(rows.getValue("bad").qishuiTrackListAvailable)
        assertTrue(rows.getValue("bad").qishuiTrackListNote.orEmpty().contains("格式"))
        assertEquals(listOf("t"), rows.getValue("flag").qishuiTracks?.map { it.remoteId })
        assertNotNull(rows.getValue("flag").qishuiTrackListNote)
        assertEquals(-1, rows.getValue("under").trackCount)
        assertEquals(2, rows.getValue("under").qishuiTracks?.size)
        assertNull(rows.getValue("full").qishuiTrackListNote)
        assertEquals(listOf("a", "b"), rows.getValue("full").qishuiTracks?.map { it.remoteId })
    }

    @Test fun aFailedSecondPageKeepsOldAndConfirmedRowsUntilACompleteReadReplacesThem() = runBlocking {
        val old = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"track","id":"old"}],"has_more":false}""") }
        val partial = readQishuiLibraryCollection("42") { cursor ->
            if (cursor.isEmpty()) response("""{"media_list":[{"track_id":"new"}],"has_more":true,"cursor":"next"}""")
            else error("分页读取失败")
        }
        assertNotNull(partial.warning)
        val liked = partial.retainingPartial(old.rows).single()
        assertEquals(listOf("new", "old"), liked.qishuiTracks?.map { it.remoteId })
        assertEquals(-1, liked.trackCount)
        val empty = readQishuiLibraryCollection("42") { response("""{"media_list":[],"has_more":false,"total":0}""") }
        assertEquals(0, empty.retainingPartial(listOf(liked)).single().trackCount)
        assertNull(empty.warning)
        val unrecognized = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"unknown","id":"wrong"}],"has_more":false}""") }
        assertNotNull(unrecognized.warning)
        assertTrue(unrecognized.rows.isEmpty())
        assertThrows(CancellationException::class.java) {
            runBlocking { readQishuiLibraryCollection("42") { throw CancellationException("switched") } }
        }
        Unit
    }

    @Test fun regularAndCollectedPlaylistsShareIdentityAndKeepBothOwnershipAndKnownTracks() = runBlocking {
        val directory = readQishuiDirectory("42") { response("""{"playlists":[{"id":"p","name":"自建","owner_id":"42"}],"has_more":false}""") }
        val mixed = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"playlist","id":"p","name":"自建",
            "tracks":[{"id":"t","name":"甲"}],"track_count":1}],"has_more":false}""") }
        val bound = mergeQishuiLibraryRows(directory.rows, mixed.rows).single { it.id == "p" }.bindQishuiDirectory("g", "42")
        assertEquals(QishuiPlaylistOwnership.OWNED, bound.qishuiOwnership)
        assertTrue(bound.qishuiInCollection)
        assertEquals(listOf("t"), bound.qishuiTracks?.map { it.remoteId })
        assertTrue(bound.belongsToQishuiLibrary("42", "g"))
        assertFalse(bound.belongsToQishuiLibrary("42", "new-generation"))
        assertFalse(bound.belongsToQishuiLibrary("other-account", "g"))
        assertFalse(bound.belongsToQishuiLibrary(null, null))
        assertFalse(bound.writable)

        val regular = directory.rows.single().bindQishuiDirectory("g", "42")
        val collectedRow = mixed.rows.single { it.id == "p" }
        val current = collectedRow.bindQishuiDirectory("g", "42")
        val otherAccount = collectedRow.bindQishuiDirectory("g", "other-account")
        val oldLogin = regular.bindQishuiDirectory("old-login", "42")
        assertNull(qishuiLibraryDetail("p", "42", "g", listOf(oldLogin), listOf(otherAccount)))
        assertEquals(regular, qishuiLibraryDetail("p", "42", "g", listOf(regular), listOf(otherAccount)))
        assertEquals(current, qishuiLibraryDetail("p", "42", "g", listOf(oldLogin), listOf(current)))
        assertEquals(bound, qishuiLibraryDetail("p", "42", "g", listOf(regular), listOf(current)))
    }

    @Test fun detailUsesCompleteOrderAndKeepsSongsWhenTwoSourcesDisagree() = runBlocking {
        val directory = readQishuiDirectory("42") { response("""{"playlists":[
            {"id":"full","name":"完整","track_count":3,"tracks":[{"id":"b"}]},
            {"id":"parts","name":"节选","track_count":5,"tracks":[{"id":"a"},{"id":"b"}]},
            {"id":"zero","name":"零首","track_count":0},
            {"id":"counts","name":"计数","track_count":2},
            {"id":"order","name":"顺序","track_count":2,"tracks":[{"id":"b"},{"id":"a"}]},
            {"id":"changed","name":"不同歌曲","track_count":1,"tracks":[{"id":"a"}]}],"has_more":false}""") }
        val collection = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"id":"full","type":"playlist","track_count":3,"tracks":[{"id":"c"},{"id":"b"},{"id":"a"}]},
            {"id":"parts","type":"playlist","track_count":5,"tracks":[{"id":"b"},{"id":"c"}]},
            {"id":"zero","type":"playlist","tracks":[{"id":"z"}]},
            {"id":"counts","type":"playlist","track_count":5},
            {"id":"order","type":"playlist","track_count":2,"tracks":[{"id":"a"},{"id":"b"}]},
            {"id":"changed","type":"playlist","track_count":1,"tracks":[{"id":"d"}]}],"has_more":false}""") }
        val rows = mergeQishuiLibraryRows(directory.rows, collection.rows).associateBy { it.id }
        fun ids(key: String) = rows.getValue(key).qishuiTracks?.map { it.remoteId }
        assertEquals(listOf("c", "b", "a"), ids("full"))
        assertNull(rows.getValue("full").qishuiTrackListNote)
        assertEquals(listOf("a", "b", "c"), ids("parts"))
        assertEquals(5, rows.getValue("parts").trackCount)
        assertTrue(rows.getValue("parts").qishuiTrackListNote.orEmpty().contains("顺序"))
        assertEquals(listOf("z"), ids("zero"))
        assertEquals(-1, rows.getValue("zero").trackCount)
        assertNotNull(rows.getValue("zero").qishuiTrackListNote)
        assertEquals(-1, rows.getValue("counts").trackCount)
        assertFalse(rows.getValue("counts").qishuiTrackListAvailable)
        assertNotNull(rows.getValue("counts").qishuiTrackListNote)
        assertEquals(listOf("b", "a"), ids("order"))
        assertTrue(rows.getValue("order").qishuiTrackListNote.orEmpty().contains("顺序"))
        assertEquals(listOf("a", "d"), ids("changed"))
        assertEquals(-1, rows.getValue("changed").trackCount)
        assertNotNull(rows.getValue("changed").qishuiTrackListNote)
    }

    @Test fun malformedMixedPlaylistKeepsLaterTracksAndPreviouslyCollectedEntities() = runBlocking {
        val earlier = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"type":"album","id":"a","name":"专辑"},{"type":"artist","id":"s","name":"歌手"}],"has_more":false}""") }
        val partial = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"type":"playlist","id":"bad","track_count":{}},
            {"type":"track","id":"t","album":{"id":"a","name":"专辑"},"artists":[{"id":"s","name":"歌手"}]}],
            "has_more":false}""") }
        assertNotNull(partial.warning)
        assertTrue(partial.rows.none { it.id == "bad" })
        val retained = partial.retainingPartial(earlier.rows)
        val liked = retained.single { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }
        assertEquals(listOf("t"), liked.qishuiTracks?.map { it.remoteId })
        for (kind in listOf(QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST)) {
            val entity = retained.single { it.qishuiLibraryKind == kind }
            assertTrue(entity.qishuiInCollection)
            assertFalse(entity.qishuiFromLikedTracks)
            assertEquals(-1, entity.trackCount)
            assertEquals(listOf("t"), entity.qishuiTracks?.map { it.remoteId })
            assertTrue(entity.qishuiTrackListNote.orEmpty().contains("署名"))
        }
        val nextPartial = readQishuiLibraryCollection("42") { response("""{"media_list":[
            {"track_id":"u","album":{"id":"a","name":"专辑"},"artists":[{"id":"s","name":"歌手"}]},
            {"type":"unknown","id":"x"}],"has_more":false}""") }
        val again = nextPartial.retainingPartial(retained)
        for (kind in listOf(QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST)) {
            val entity = again.single { it.qishuiLibraryKind == kind }
            assertTrue(entity.qishuiInCollection)
            assertEquals(-1, entity.trackCount)
            assertEquals(listOf("u", "t"), entity.qishuiTracks?.map { it.remoteId })
        }
    }

    @Test fun directoryAndCollectionEachSurviveFailureOfTheOtherSource() = runBlocking {
        val failingDirectory = runCatching { readQishuiDirectory("42") { response("""{"status_code":3}""") } }
        val collection = readQishuiLibraryCollection("42") { response("""{"media_list":[{"type":"track","id":"t"}],"has_more":false}""") }
        assertTrue(failingDirectory.isFailure)
        assertEquals(1, mergeQishuiLibraryRows(failingDirectory.getOrNull()?.rows.orEmpty(), collection.rows).single().trackCount)
        val partialDirectory = readQishuiDirectory("42") { cursor ->
            if (cursor.isEmpty()) response("""{"playlists":[{"id":"p","name":"单"}],"has_more":true,"next_cursor":"next"}""") else error("连接失败")
        }
        val failingCollection = runCatching { readQishuiLibraryCollection("42") { response("""{"data":{}}""") } }
        assertNotNull(partialDirectory.warning)
        assertTrue(failingCollection.isFailure)
        assertEquals("p", mergeQishuiLibraryRows(partialDirectory.rows, failingCollection.getOrNull()?.rows.orEmpty()).single().id)
    }
}
