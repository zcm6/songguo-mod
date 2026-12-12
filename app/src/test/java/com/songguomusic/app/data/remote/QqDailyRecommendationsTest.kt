package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.qqSongIdentifiers
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QqDailyRecommendationsTest {
    private val playlistId = 9_100_000_071L
    private val radio = json("""{"type":100,"title":"个性电台","id":3001}""")
    private val ordinary = json("""{"type":500,"title":"周末歌单","id":3002,"song_cnt":30}""")

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun success(data: JsonObject) = json("""{"code":0,"req":{"code":0,"data":$data}}""")

    private fun dailyCard(id: Long = playlistId, count: Int? = null) = buildJsonObject {
        put("type", 500)
        put("title", "每日30首")
        put("id", id.toString())
        if (count != null) put("song_cnt", count)
    }

    private fun feedData(vararg cards: JsonObject) = json("""
        {"v_shelf":[
          {"v_niche":[{"v_card":[]}]},
          {"v_niche":[{"v_card":[]},{"v_card":${JsonArray(cards.asList())}}]}
        ]}
    """)

    private fun feed(vararg cards: JsonObject) = success(feedData(*cards))

    private fun track(id: Int, mid: String = "Track$id") =
        json("""{"id":$id,"mid":"$mid","name":"曲目$id"}""")

    private fun page(rows: List<JsonElement>, total: Int? = null, more: Boolean? = null, id: Long? = null) =
        success(buildJsonObject {
            if (id != null) put("dirinfo", buildJsonObject { put("id", id) })
            if (total != null) put("total_song_num", total)
            if (more != null) put("hasmore", more)
            put("songlist", JsonArray(rows))
            put("songlist_size", rows.size)
        })

    private fun read(feed: JsonObject, vararg pages: Pair<Int, JsonObject>, expectedId: Long = playlistId): QqDailyPlaylist {
        var requests = 0
        try {
            return runBlocking {
                readQqDailyPlaylist("fixture-host") { module, method, param ->
                    val index = requests++
                    if (index == 0) {
                        assertEquals("music.recommend.RecommendFeed", module)
                        assertEquals("get_recommend_feed", method)
                        feed
                    } else {
                        val (offset, result) = pages.getOrNull(index - 1) ?: throw AssertionError("多余的详情请求 $index")
                        assertEquals("music.srfDissInfo.aiDissInfo", module)
                        assertEquals("uniform_get_Dissinfo", method)
                        assertEquals(expectedId, param.getValue("disstid").jsonPrimitive.long)
                        assertEquals(offset, param.getValue("song_begin").jsonPrimitive.int)
                        assertTrue(param.getValue("song_num").jsonPrimitive.int > 0)
                        assertEquals("fixture-host", param.getValue("enc_host_uin").jsonPrimitive.content)
                        result
                    }
                }
            }
        } finally {
            assertEquals("实际读取的推荐页和详情页数量", 1 + pages.size, requests)
        }
    }

    private fun assertRejected(feed: JsonObject, vararg pages: Pair<Int, JsonObject>) {
        assertThrows(IllegalStateException::class.java) { read(feed, *pages) }
    }

    @Test fun followsTheDailyCardIdAcrossShortPagesAndKeepsAllTracksInServiceOrder() {
        val order = (33 downTo 3).toList()
        val daily = dailyCard(count = order.size)
        val first = listOf(json("""{"track":${track(33)}}"""), track(32))
        val result = read(
            feed(radio, ordinary, daily, daily),
            0 to page(first, total = order.size, more = true, id = playlistId),
            2 to page(order.drop(2).map { track(it) }, more = false),
        )
        assertEquals(playlistId, result.id)
        assertEquals(order.map { it.toString() }, result.songs.map { it.qqSongIdentifiers().id })
        assertEquals(order.map { "曲目$it" }, result.songs.map { it.title })
        assertTrue(result.songs.all { it.source == MusicSource.QQ })
    }

    @Test fun aNewFeedSuppliesItsOwnIdAndCanHaveZeroFiveOrThirtyTracks() {
        for (size in listOf(0, 5, 30)) {
            val id = playlistId + 1 + size
            val rows = (1..size).map { track(it) }
            val result = read(feed(dailyCard(id)), 0 to page(rows, total = size, id = id), expectedId = id)
            assertEquals(id, result.id)
            assertEquals((1..size).map { it.toString() }, result.songs.map { it.qqSongIdentifiers().id })
        }
        val byEndFlag = read(feed(dailyCard()), 0 to page(listOf(track(4)), more = false))
        assertEquals("4", byEndFlag.songs.single().qqSongIdentifiers().id)
    }

    @Test fun rejectsRadioOrdinaryAndAmbiguousCardsBeforeAnyDetailRequest() {
        val radioWithDailyTitle = json("""{"type":100,"title":"每日30首","id":3003}""")
        val similarTitle = json("""{"type":500,"title":"每日30首精选","id":3004}""")
        assertRejected(feed())
        assertRejected(feed(radio, ordinary, radioWithDailyTitle, similarTitle))
        assertRejected(feed(dailyCard(), dailyCard(playlistId + 1)))
    }

    @Test fun rejectsMissingNonNumericNonPositiveAndOverflowingPlaylistIds() {
        assertRejected(feed(json("""{"type":500,"title":"每日30首"}""")))
        for (id in listOf("null", "0", "-1", "\"unknown\"", "\"9223372036854775808\"")) {
            assertRejected(feed(json("""{"type":500,"title":"每日30首","id":$id}""")))
        }
    }

    @Test fun rejectsInvalidConflictingOrUnfulfilledCardCounts() {
        assertRejected(feed(dailyCard(count = -1)))
        assertRejected(feed(dailyCard(count = 1), dailyCard(count = 2)))
        val recommendations = feed(dailyCard(count = 2))
        assertRejected(recommendations, 0 to page(listOf(track(4)), total = 1, more = false))
        assertRejected(recommendations, 0 to page(listOf(track(4)), more = false))
    }

    @Test fun rejectsTheWrongPlaylistOnTheFirstOrLaterPage() {
        val recommendations = feed(dailyCard())
        assertRejected(recommendations, 0 to page(emptyList(), total = 0, id = playlistId + 1))
        val wrongSecond = success(json("""{"dirinfo":{"dissid":${playlistId + 1}},"songlist":[${track(9)}],"hasmore":0}"""))
        assertRejected(recommendations, 0 to page(listOf(track(7)), total = 2, id = playlistId), 1 to wrongSecond)
    }

    @Test fun explicitGlobalPlaylistIdsTakePrecedenceOverTheAccountDirectoryAndGenericId() {
        val recommendations = feed(dailyCard())
        fun detail(info: JsonObject) = success(json("""{"dirinfo":$info,"songlist":[${track(6)}],"total_song_num":1}"""))

        for (info in listOf(
            json("""{"dirid":17,"tid":"$playlistId"}"""),
            json("""{"dirid":17,"id":17,"tid":"$playlistId"}"""),
            json("""{"dirid":17,"id":17,"dissid":"$playlistId"}"""),
            json("""{"dirid":17,"id":17,"disstid":"$playlistId"}"""),
        )) {
            val result = read(recommendations, 0 to detail(info))
            assertEquals(playlistId, result.id)
            assertEquals("6", result.songs.single().qqSongIdentifiers().id)
        }
        for (info in listOf(
            json("""{"id":19}"""),
            json("""{"tid":19}"""),
            json("""{"id":"$playlistId","tid":19}"""),
            json("""{"tid":"$playlistId","dissid":19}"""),
        )) assertRejected(recommendations, 0 to detail(info))
    }

    @Test fun rejectsRepeatedTracksAndConflictingIdOrMidAcrossPages() {
        val recommendations = feed(dailyCard())
        val first = page(listOf(track(8, "TrackEight")), total = 2)
        for (duplicate in listOf(track(8, "TrackEight"), track(8, "OtherMid"), track(19, "TrackEight"))) {
            assertRejected(recommendations, 0 to first, 1 to page(listOf(duplicate), more = false))
        }
    }

    @Test fun rejectsMissingMalformedOrUnconfirmedTrackLists() {
        val recommendations = feed(dailyCard())
        val song = track(5)
        for (data in listOf(
            json("""{"total_song_num":0}"""),
            json("""{"total_song_num":0,"songlist":{}}"""),
            json("""{"songlist":[]}"""),
            json("""{"songlist":[$song],"songlist_size":2,"hasmore":0}"""),
            json("""{"songlist":[$song],"hasmore":"unknown"}"""),
            json("""{"songlist":[],"total_song_num":-1}"""),
        )) assertRejected(recommendations, 0 to success(data))
        assertRejected(recommendations, 0 to page(listOf(song, JsonNull), total = 2))
        val withoutIdentity = json("""{"name":"无歌曲标识"}""")
        val failure = assertThrows(IllegalStateException::class.java) {
            read(recommendations, 0 to page(listOf(song, withoutIdentity), total = 2))
        }
        assertEquals("QQ 音乐返回的每日推荐曲目信息不完整，请重新加载", failure.message)
    }

    @Test fun rejectsPrematureEndStalledContinuationAndChangingTotals() {
        val recommendations = feed(dailyCard())
        val first = page(listOf(track(1)), total = 2, more = true)
        assertRejected(recommendations, 0 to page(listOf(track(1)), total = 2, more = false))
        assertRejected(recommendations, 0 to page(listOf(track(1)), total = 1, more = true))
        assertRejected(recommendations, 0 to first, 1 to page(emptyList(), more = true))
        assertRejected(recommendations, 0 to first, 1 to page(listOf(track(2)), total = 3))
        assertRejected(recommendations, 0 to first, 1 to page(listOf(track(2), track(3)), more = false))
    }

    @Test fun bothEndpointsRequireAConfirmedResponseAndHonorDataLevelErrors() {
        val validFeed = feedData(dailyCard())
        val validDetail = json("""{"songlist":[],"total_song_num":0}""")
        for (data in listOf(validFeed, validDetail)) {
            for (failed in listOf(
                json("""{"code":7,"req":{"code":0,"data":$data}}"""),
                json("""{"code":0,"req":{"code":8,"data":$data}}"""),
                json("""{"code":0,"ret":7,"req":{"code":0,"data":$data}}"""),
                json("""{"code":0,"req":{"code":0,"ret":8,"data":$data}}"""),
                success(JsonObject(data + ("ret" to JsonPrimitive(-9)))),
                success(JsonObject(data + ("retCode" to JsonPrimitive(-9)))),
                json("""{"req":{"code":0,"data":$data}}"""),
                json("""{"code":0,"req":{"data":$data}}"""),
                json("""{"code":0,"req_0":{"code":0,"data":$data}}"""),
            )) {
                if (data == validFeed) assertRejected(failed) else assertRejected(success(validFeed), 0 to failed)
            }
        }
    }

    private val day = LocalDate.of(2026, 12, 9)
    private val oldRadioCache = """
        {"windowDate":"2026-12-09","loadedAt":100,"accountId":"42","songs":[
          {"id":5,"title":"电台旧曲","artist":"甲","album":"专辑","albumId":1,"durationMs":45000,
           "path":null,"dateAddedSec":0,"track":1,"source":"QQ","remoteId":"5"}
        ]}
    """

    @Test fun rejectsOldRadioDiskJsonEvenOnTheSameDayForTheSameAccount() {
        val cached = Json.decodeFromString(CachedPlatformDailyPayload.serializer(), oldRadioCache)
        assertEquals("电台旧曲", cached.songs.single().title)
        assertNull(cached.qqDailyPlaylistId)
        assertFalse(cached.canRestore(MusicSource.QQ, "42", day))
    }

    @Test fun diskRestoreRequiresTheMatchingAccountDayAndPositivePlaylistIdWithQqTracks() {
        val daily = read(feed(dailyCard()), 0 to page(listOf(track(6)), total = 1))
        val saved = CachedPlatformDailyPayload(windowDate = day.toString(), loadedAt = 101L, songs = daily.songs,
            accountId = "42", qqDailyPlaylistId = daily.id)
        val serializer = CachedPlatformDailyPayload.serializer()
        val restored = Json.decodeFromString(serializer, Json.encodeToString(serializer, saved))
        assertTrue(restored.canRestore(MusicSource.QQ, "42", day))
        assertTrue(restored.copy(songs = emptyList()).canRestore(MusicSource.QQ, "42", day))
        assertFalse(restored.canRestore(MusicSource.QQ, "43", day))
        assertFalse(restored.copy(accountId = "").canRestore(MusicSource.QQ, "", day))
        assertFalse(restored.canRestore(MusicSource.QQ, "42", day.plusDays(1)))
        assertFalse(restored.canRestore(MusicSource.QQ, "42", day.minusDays(1)))
        for (id in listOf(0L, -1L)) assertFalse(restored.copy(qqDailyPlaylistId = id).canRestore(MusicSource.QQ, "42", day))
        val foreignTrack = restored.songs.single().copy(source = MusicSource.KUGOU)
        assertFalse(restored.copy(songs = restored.songs + foreignTrack).canRestore(MusicSource.QQ, "42", day))
    }

    @Test fun normalMusicLoginUsesItsOwnTicketAndCanonicalAccountId() {
        val session = normalizeQqQrCookies(mapOf("uin" to "o00042", "qqmusic_key" to "fixture-music-ticket",
            "p_skey" to "fixture-web-key", "loginType" to "1"))
        val comm = qqDailyAccountComm(session, "42")
        assertEquals("42", comm.getValue("uin").jsonPrimitive.content)
        assertEquals("fixture-music-ticket", comm.getValue("authst").jsonPrimitive.content)
        assertEquals(1, comm.getValue("tmeLoginType").jsonPrimitive.int)
        assertEquals("json", comm.getValue("format").jsonPrimitive.content)
        val preferred = qqDailyAccountComm(session + ("tmeLoginType" to "2"), "42")
        assertEquals(2, preferred.getValue("tmeLoginType").jsonPrimitive.int)
        assertFalse("tmeLoginType" in qqDailyAccountComm(session - "loginType", "42"))
    }

    @Test fun rejectsWebOrRefreshKeysAndMusicTicketsFromAnotherAccount() {
        val webOnly = mapOf("uin" to "42", "skey" to "fixture-web-key", "p_skey" to "fixture-web-key",
            "psrf_qqrefresh_token" to "fixture-refresh")
        for (cookies in listOf(webOnly, webOnly + ("qm_keyst" to " "))) {
            assertThrows(IllegalStateException::class.java) { qqDailyAccountComm(normalizeQqQrCookies(cookies), "42") }
        }
        for ((id, owner) in listOf("42" to "43", "" to "", "o000" to "0", "abc" to "abc")) {
            val cookies = mapOf("musicid" to id, "qm_keyst" to "fixture-music-ticket")
            assertThrows(IllegalStateException::class.java) { qqDailyAccountComm(cookies, owner) }
        }
    }
}
