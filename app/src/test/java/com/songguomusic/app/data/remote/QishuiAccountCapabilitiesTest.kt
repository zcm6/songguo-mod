package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.screens.playlist.canDeletePlatformPlaylist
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

class QishuiAccountCapabilitiesTest {
    @Test fun emptyArtistCollectionEnvelopeSucceedsWithoutWarning() = runBlocking {
        val liked = PlatformPlaylist(
            source = MusicSource.QISHUI,
            id = QISHUI_LIKED_VIEW_ID,
            name = "我喜欢的音乐",
            trackCount = 0,
            artworkUrl = "",
            writable = true,
            favorite = true,
            owned = true,
            platformData = mapOf(
                "qishuiLibraryKind" to QishuiLibraryKind.LIKED_TRACKS.name,
                "qishuiOwnership" to QishuiPlaylistOwnership.OWNED.name,
                QISHUI_DIRECTORY_OWNER to "101",
                "qishuiNativePlaylistId" to "70001",
                "qishuiPlaylistType" to "1",
                "qishuiDetailComplete" to "true",
            ),
            qishuiTracks = emptyList(),
        )
        val result = readQishuiAccountCollections(
            accountId = "101",
            loadMixed = { Json.parseToJsonElement("""{"status_info":{"log_id":"m1"}}""").jsonObject },
            loadArtists = { Json.parseToJsonElement("""{"status_info":{"log_id":"a1"},"next_cursor":"0_0"}""").jsonObject },
            loadLiked = { liked },
        )
        assertNull(result.warning)
        assertTrue(result.sectionWarnings.isEmpty())
        assertTrue(QishuiLibraryKind.ARTIST in result.confirmedKinds.orEmpty())
    }

    @Test fun playlistWritabilityAndDeleteGateMatchOfficialPlaylistTypes() = runBlocking {
        val directory = readQishuiPlaylists("101") {
            Json.parseToJsonElement(
                """{"playlists":[
                    {"id":"1001","title":"我喜欢的音乐","type":1,"owner":{"id":"101","nickname":"甲"}},
                    {"id":"1002","title":"普通自建","type":2,"owner":{"id":"101","nickname":"甲"}},
                    {"id":"1003","title":"协作自建","type":11,"owner":{"id":"101","nickname":"甲"}},
                    {"id":"1004","title":"抖音收藏","type":4,"owner":{"id":"101","nickname":"甲"}},
                    {"id":"1005","title":"他人歌单","type":2,"is_collected":true,"owner":{"id":"202","nickname":"乙"}}
                ],"has_more":false}""",
            ).jsonObject
        }.map { it.bindQishuiDirectory("gen-1", "101") }

        val liked = directory.first { it.favorite }
        val ordinary = directory.first { it.id == "1002" }
        val collab = directory.first { it.id == "1003" }
        val douyin = directory.first { it.id == "1004" }
        val collected = directory.first { it.id == "1005" }

        assertTrue(liked.writable && liked.isQishuiWritable())
        assertFalse(liked.isQishuiOrdinaryWritable())
        assertFalse(canDeletePlatformPlaylist(liked.source, liked.id, liked.platformData, liked.owned, liked.writable, liked.favorite))

        assertTrue(ordinary.writable && ordinary.isQishuiOrdinaryWritable())
        assertTrue(canDeletePlatformPlaylist(ordinary.source, ordinary.id, ordinary.platformData, ordinary.owned, ordinary.writable, ordinary.favorite))

        assertTrue(collab.writable && collab.isQishuiOrdinaryWritable())
        assertTrue(canDeletePlatformPlaylist(collab.source, collab.id, collab.platformData, collab.owned, collab.writable, collab.favorite))

        assertFalse(douyin.writable || douyin.isQishuiWritable() || douyin.isQishuiOrdinaryWritable())
        assertFalse(canDeletePlatformPlaylist(douyin.source, douyin.id, douyin.platformData, douyin.owned, douyin.writable, douyin.favorite))

        assertFalse(collected.writable || collected.isQishuiWritable())
    }

    @Test fun parsesCommerceMembershipAndFeedTracksAndPcWriteEnvelope() {
        val svip = Json.parseToJsonElement(
            """{"status_info":{"log_id":"1"},"membership":{"is_membership":true,"membership_type":"svip","expire_time":2000000000}}""",
        ) as JsonObject
        assertEquals(2, parseQishuiCommerceVip(svip, nowEpochSec = 1700000000L))
        assertEquals(0, parseQishuiCommerceVip(svip, nowEpochSec = 2000000001L))

        val vip = Json.parseToJsonElement(
            """{"membership":{"is_membership":true,"membership_type":"free_vip","expire_time":0}}""",
        ) as JsonObject
        assertEquals(1, parseQishuiCommerceVip(vip, nowEpochSec = 1700000000L))

        val nonMember = Json.parseToJsonElement(
            """{"membership":{"is_membership":false,"membership_type":"svip"}}""",
        ) as JsonObject
        assertEquals(0, parseQishuiCommerceVip(nonMember))

        val feed = Json.parseToJsonElement(
            """{"status_info":{"log_id":"f1"},"items":[
                {"type":"track","entity":{"track_wrapper":{"track":{"id":"7520121675850516521","name":"我","duration":245000,"artists":[{"id":"11","name":"王家豪"}]}}}},
                {"type":"track","entity":{"track_wrapper":{"track":{"id":"7520121675850516521","name":"我","duration":245000}}}},
                {"type":"track","entity":{"track_wrapper":{"track":{"id":"6804673112689346562","name":"光年之外","duration":235000,"artists":[{"id":"22","name":"邓紫棋"}]}}}}
            ]}""",
        ) as JsonObject
        val songs = parseQishuiFeedTracks(feed)
        assertEquals(listOf("7520121675850516521", "6804673112689346562"), songs.map { it.remoteId })
        assertEquals("王家豪", songs[0].artist)

        // Protobuf3 omitempty success envelope vs business error
        requireQishuiPcWriteSuccess(Json.parseToJsonElement("""{"status_info":{"log_id":"ok"}}""") as JsonObject)
        assertEquals(
            "7600123456",
            parseQishuiCreatedPlaylistId(
                Json.parseToJsonElement("""{"status_info":{"log_id":"ok"},"playlist":{"id":"7600123456"}}""") as JsonObject,
            ),
        )
        assertThrows(QishuiBusinessRejection::class.java) {
            requireQishuiPcWriteSuccess(Json.parseToJsonElement("""{"status_code":1000016}""") as JsonObject)
        }
    }
}
