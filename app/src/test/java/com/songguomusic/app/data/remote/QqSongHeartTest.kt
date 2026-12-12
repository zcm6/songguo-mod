package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqSongIdentifiers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QqSongHeartTest {
    private val cookie = "musicid=19; qm_keyst=fixture; tmeLoginType=2; nickname=中文昵称; refresh_token=unused"
    private val owner = "19"
    private val mid = "003HeartA"
    private val number = 731L
    private val midRow get() = row("""{"mid":"$mid","name":"目录歌曲"}""")
    private val numberRow get() = row("""{"songmid":"00731","songname":"旧歌曲"}""")
    private val pairRow get() = row("""{"mid":"$mid","id":$number,"name":"目录歌曲","songtype":13}""")
    private val other get() = row("""{"mid":"003Other","id":732,"name":"另一首"}""")

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun row(text: String): Song = parseQqPlaylistSong(json(text), QqPlaylistSection.STANDARD)
    private fun rpc(data: String) = json("""{"code":0,"req":{"code":0,"data":$data}}""")
    private fun body(request: Request) = json(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())
    private fun op(request: Request) = body(request).getValue("req").jsonObject
    private fun method(request: Request) = op(request).getValue("method").jsonPrimitive.content
    private fun param(request: Request) = op(request).getValue("param").jsonObject
    private fun detail() = rpc("""{"track_info":{"id":$number,"mid":"$mid"}}""")
    private fun status(liked: Boolean) = rpc("""{"m_fan":{"$mid":$liked,"003Other":true}}""")
    private fun ack() = rpc("""{"retCode":0,"result":{"dirId":201}}""")

    @Test fun aMidIsReadDirectlyUsingOnlyTheCurrentAppsSession() = runBlocking {
        for (song in listOf(midRow, pairRow)) {
            for (liked in listOf(true, false)) {
                var requests = 0
                val heart = QqSongHeart(song, cookie, owner) { request ->
                    requests++
                    assertEquals("https://u.y.qq.com/cgi-bin/musicu.fcg", request.url.toString())
                    assertEquals("uin=19; qqmusic_uin=19; qm_keyst=fixture; qqmusic_key=fixture", request.header("Cookie"))
                    assertTrue(request.header("User-Agent").orEmpty().startsWith("SongguoMusic/"))
                    val comm = body(request).getValue("comm").jsonObject
                    assertEquals(setOf("format", "uin", "authst", "tmeLoginType"), comm.keys)
                    assertEquals(owner, comm.getValue("uin").jsonPrimitive.content)
                    assertEquals("music.musicasset.SongFavRead", op(request).getValue("module").jsonPrimitive.content)
                    assertEquals("IsSongFanByMid", method(request))
                    assertEquals(json("""{"v_songMid":["$mid"]}"""), param(request))
                    status(liked)
                }
                assertEquals(QqSongHeartStatus("QQ:$mid", liked), heart.status())
                assertEquals(1, requests)
            }
        }
    }

    @Test fun otherMidsMissingFieldsAndNonBooleansDoNotMeanUnliked() {
        for (data in listOf("{}", """{"m_fan":[]}""", """{"m_fan":{"003Other":false}}""",
            """{"m_fan":{"$mid":"false"}}""", """{"m_fan":{"$mid":0}}""", """{"m_fan":{"$mid":null}}""")) {
            val failure = assertThrows(QqSongHeartException::class.java) { runBlocking { QqSongHeart(midRow, cookie, owner) { rpc(data) }.status() } }
            assertEquals(QqHeartIssue.STATUS_UNKNOWN.userMessage, failure.userMessage)
        }
        for (rejected in listOf(rpc("""{"ret":403,"m_fan":{"$mid":true}}"""),
            json("""{"code":0,"req":{"code":80105,"data":{"m_fan":{"$mid":true}}}}"""))) {
            assertThrows(QqMusicuRejected::class.java) { runBlocking { QqSongHeart(midRow, cookie, owner) { rejected }.status() } }
        }
    }

    @Test fun writesResolveAnEchoedPairWithoutRequiringATitleOrUsingTheDirectoryType() = runBlocking {
        val song = pairRow
        val heart = QqSongHeart(song, cookie, owner) { request ->
            assertEquals("get_song_detail_yqq", method(request))
            assertEquals(json("""{"song_type":0,"song_mid":"$mid","song_id":"0"}"""), param(request))
            detail()
        }
        val verified = heart.trackForWrite()
        assertEquals(song.stableKey, verified.stableKey)
        assertEquals(song.title, verified.title)
        assertEquals(QqSongIdentifiers(number.toString(), mid), verified.qqSongIdentifiers())
        assertNull(verified.platformData["songtype"])
        for (adding in listOf(true, false)) {
            val request = qqTrackWriteRequest(cookie, owner, qqFavoritePlaylist(owner), verified, adding)
            assertEquals(if (adding) "AddSonglist" else "DelSonglist", method(request))
            assertEquals("201", param(request).getValue("dirId").jsonPrimitive.content)
            assertEquals(json("""{"songId":$number,"songType":0}"""), param(request).getValue("v_songInfo").jsonArray.single())
            assertTrue(request.header("User-Agent").orEmpty().startsWith("SongguoMusic/"))
            assertFalse(body(request).getValue("comm").jsonObject.containsKey("tmeAppID"))
        }
    }

    @Test fun numericLegacyRowsResolveOnceBeforeTheFirstStatusAndKeepTheirKey() = runBlocking {
        val calls = mutableListOf<String>()
        val song = numberRow
        val heart = QqSongHeart(song, cookie, owner) { req ->
            calls += method(req)
            when (method(req)) {
                "get_song_detail_yqq" -> {
                    assertEquals(json("""{"song_type":0,"song_id":$number}"""), param(req))
                    detail()
                }
                "IsSongFanByMid" -> status(true)
                else -> throw AssertionError(method(req))
            }
        }
        val fact = QqSongHeartStatus("QQ:$number|$mid", true)
        assertEquals(fact, heart.status())
        val verified = heart.trackForWrite()
        assertEquals(song.stableKey, verified.stableKey)
        assertSame(verified, heart.trackForWrite())
        assertEquals(fact, heart.status())
        assertEquals(listOf("get_song_detail_yqq", "IsSongFanByMid", "IsSongFanByMid"), calls)
    }

    @Test fun conflictingMissingOrForeignTrackIdentifiersCannotSupplyTheWriteNumber() {
        val responses = listOf("""{"mid":"$mid","id":732}""", """{"mid":"003Other","id":$number}""",
            """{"id":$number}""", """{"mid":"$mid","albumid":$number}""", """{"mid":"$mid","file":{"id":$number}}""",
            """{"mid":"$mid","songmid":"003Other","id":$number}""", """{"mid":"$mid","id":$number,"songid":732}""",
            """{"mid":"$mid","songtype":-1,"id":$number}""")
        for (fields in responses) {
            val failure = assertThrows(QqSongHeartException::class.java) { runBlocking {
                QqSongHeart(pairRow, cookie, owner) { rpc("""{"track_info":$fields}""") }.trackForWrite()
            } }
            assertEquals(if ("songtype" in fields) QqHeartIssue.TYPE_UNKNOWN.userMessage else QqHeartIssue.TRACK_UNKNOWN.userMessage, failure.userMessage)
        }
        val localOnly = pairRow.copy(remoteId = null, id = number, platformData = mapOf("media_mid" to mid, "album_mid" to mid))
        assertThrows(IllegalStateException::class.java) { runBlocking {
            QqSongHeart(localOnly, cookie, owner) { throw AssertionError("unexpected request") }.status()
        } }
    }

    @Test fun accountMismatchOrMissingMusicTicketStopsBeforeNetworkAndCancellationPropagates() {
        for (invalid in listOf("musicid=20; qm_keyst=fixture", "musicid=19; p_skey=generic")) {
            assertThrows(IllegalStateException::class.java) { runBlocking {
                QqSongHeart(midRow, invalid, owner) { throw AssertionError("unexpected request") }.status()
            } }
        }
        val stopped = CancellationException("account changed")
        val thrown = assertThrows(CancellationException::class.java) { runBlocking {
            QqSongHeart(numberRow, cookie, owner) { throw stopped }.status()
        } }
        assertSame(stopped, thrown)
    }

    @Test fun explicitAddAndRemoveAreEachSubmittedOnceAndConfirmedFromTheRequestedMid() = runBlocking {
        var liked = false
        val calls = mutableListOf<String>()
        for (desired in listOf(true, true, false, false)) {
            val heart = QqSongHeart(midRow, cookie, owner) { request ->
                calls += method(request)
                when (method(request)) {
                    "get_song_detail_yqq" -> detail()
                    "IsSongFanByMid" -> status(liked)
                    else -> throw AssertionError(method(request))
                }
            }
            val target = qqTrackWriteTarget(heart.status().liked, desired) ?: continue
            val request = qqTrackWriteRequest(cookie, owner, qqFavoritePlaylist(owner), heart.trackForWrite(), target)
            confirmQqTrackWrite(target, unconfirmed = ::unconfirmedQqSongHeart, write = {
                calls += method(request)
                liked = target
                qqSongHeartWriteReceipt(ack())
            }, readBack = { heart.status().liked }, waitForSync = { throw AssertionError("unexpected repeat") })
        }
        assertFalse(liked)
        assertEquals(listOf("IsSongFanByMid", "get_song_detail_yqq", "AddSonglist", "IsSongFanByMid", "IsSongFanByMid",
            "IsSongFanByMid", "get_song_detail_yqq", "DelSonglist", "IsSongFanByMid", "IsSongFanByMid"), calls)
    }

    @Test fun refusalWrongDirectoryAndUnconfirmedReadsNeverBecomeSuccess() {
        assertEquals(QqWriteReceipt.UNKNOWN, qqSongHeartWriteReceipt(rpc("""{"retCode":0}""")))
        for (refused in listOf(rpc("""{"retCode":80105,"result":{}}"""), rpc("""{"retCode":0,"result":{"ret":403}}"""))) {
            var writes = 0
            assertThrows(QqMusicuRejected::class.java) { runBlocking {
                confirmQqTrackWrite(true, unconfirmed = ::unconfirmedQqSongHeart, write = { writes++; qqSongHeartWriteReceipt(refused) },
                    readBack = { throw AssertionError("unexpected read after denial") })
            } }
            assertEquals(1, writes)
        }
        val directory = assertThrows(QqSongHeartException::class.java) { qqSongHeartWriteReceipt(rpc("""{"retCode":0,"result":{"dirId":12}}""")) }
        assertEquals(QqHeartIssue.WRONG_DIRECTORY.userMessage, directory.userMessage)
        var writes = 0
        for (target in listOf(true, false)) {
            val heart = QqSongHeart(midRow, cookie, owner) { status(!target) }
            val failed = assertThrows(QqSongHeartException::class.java) { runBlocking {
                confirmQqTrackWrite(target, unconfirmed = ::unconfirmedQqSongHeart, write = { writes++; qqSongHeartWriteReceipt(ack()) },
                    readBack = { heart.status().liked }, waitForSync = {})
            } }
            assertEquals(if (target) QqHeartIssue.STILL_UNLIKED.userMessage else QqHeartIssue.STILL_LIKED.userMessage, failed.userMessage)
        }
        assertEquals(2, writes)
    }

    @Test fun retainedListAndRemoteErrorTextCannotConfirmAnUnavailableSongStatus() {
        val retained = FavoriteStateLedger().apply { bind(owner); restore(FavoriteSnapshot(mapOf("QQ:$number|$mid" to true), complete = true)) }
        assertEquals(true, retained.lookup("QQ:$mid"))
        val matched = QqSongHeartStatus("QQ:$mid", true)
        assertTrue(matched.confirmedFor("QQ:$number|$mid", retained))
        val wrongPair = assertThrows(QqSongHeartException::class.java) { matched.confirmedFor("QQ:999|$mid", retained) }
        assertEquals(QqHeartIssue.TRACK_UNKNOWN.userMessage, wrongPair.userMessage)
        val malformed = json("""{"message":"private fixture text","req":{"code":0,"data":{"m_fan":{"$mid":true}}}}""")
        val unavailable = assertThrows(QqSongHeartException::class.java) { runBlocking { QqSongHeart(midRow, cookie, owner) { malformed }.status() } }
        assertEquals(QqHeartIssue.STATUS_UNKNOWN.userMessage, unavailable.userMessage)
        assertEquals(true, retained.lookup("QQ:$mid"))
        for ((receipt, reason) in mapOf(QqWriteReceipt.ACCEPTED to QqHeartIssue.ACCEPTED_UNVERIFIED, QqWriteReceipt.UNKNOWN to QqHeartIssue.WRITE_UNVERIFIED)) {
            var writes = 0
            val failed = assertThrows(QqSongHeartException::class.java) { runBlocking {
                confirmQqTrackWrite(true, unconfirmed = ::unconfirmedQqSongHeart, write = { writes++; receipt }, readBack = { null }, waitForSync = {})
            } }
            assertEquals(reason.userMessage, failed.userMessage)
            assertEquals(1, writes)
            assertEquals(true, retained.lookup("QQ:$mid"))
        }
    }

    @Test fun targetedReadsAndCacheChangesPreserveOtherHeartsAndRejectRetiredOwners() = runBlocking {
        val visible = FavoriteStateLedger().apply { bind(owner); restore(FavoriteSnapshot(mapOf("QQ:732|003Other" to true))) }
        val lease = visible.beginRead()
        val observation = QqSongHeart(midRow, cookie, owner) { status(false) }.status()
        assertTrue(visible.acceptRead(lease, observation.key, observation.liked, 10L))
        assertEquals(true, visible.lookup("QQ:003Other"))
        assertEquals(false, visible.lookup("QQ:$mid"))
        assertNull(visible.lookup("QQ:003Unobserved"))
        visible.endRead(lease)
        val retired = visible.beginRead()
        visible.bind("20")
        assertFalse(visible.acceptRead(retired, observation.key, true, 11L))
        assertNull(visible.lookup(observation.key))
        val list = listOf(other, pairRow)
        assertSame(list, reconcileQqSongHeart(list, pairRow, true))
        assertEquals(listOf(other), reconcileQqSongHeart(list, pairRow, false))
        assertEquals(listOf(pairRow, other), reconcileQqSongHeart(listOf(other), pairRow, true))
        val ambiguous = listOf(row("""{"mid":"$mid","id":900,"name":"冲突标识"}"""), other)
        assertSame(ambiguous, reconcileQqSongHeart(ambiguous, pairRow, false))
    }
}
