package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiArtistFollowTest {
    private fun obj(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun collectedArtistParserExtractsIdNameArtworkAndCounts() {
        val artist = qishuiCollectedArtistFromJson(obj("""{
            "id":"6604109823764482055",
            "name":"周杰伦",
            "url_avatar":{"urls":["https://p3.douyinpic.com/img/"],"uri":"tos-cn-i-avatar"},
            "count_tracks":120,
            "count_albums":15
        }"""))
        assertNotNull(artist)
        assertEquals(MusicSource.QISHUI, artist!!.source)
        assertEquals("6604109823764482055", artist.id)
        assertEquals("周杰伦", artist.name)
        assertEquals(120, artist.songCount)
        assertEquals(15, artist.albumCount)
        assertTrue(artist.artworkUrl.orEmpty().startsWith("https://p3.douyinpic.com/img/"))
    }

    @Test fun artistFollowTargetRoutesRegularAndUserArtistsDistinctly() {
        val regular = parseQishuiArtistFollowTarget(
            obj("""{"artist_info":{"id":"123456","user_artist_type":1}}"""),
            "123456",
        )
        assertEquals(QishuiArtistFollowTarget.Artist("123456"), regular)

        val defaultType = parseQishuiArtistFollowTarget(
            obj("""{"artist_info":{"id":"123456","user_artist_type":0}}"""),
            "123456",
        )
        assertEquals(QishuiArtistFollowTarget.Artist("123456"), defaultType)

        val userArtist = parseQishuiArtistFollowTarget(
            obj("""{"artist_info":{"id":"123456","user_artist_type":2,"user":{"id":"987654"}}}"""),
            "123456",
        )
        assertEquals(QishuiArtistFollowTarget.User("987654"), userArtist)

        assertThrows(IllegalStateException::class.java) {
            parseQishuiArtistFollowTarget(obj("""{"artist_info":{"id":"999999","user_artist_type":1}}"""), "123456")
        }
    }

    @Test fun userFollowStatusAndMutationAckValidateFollowStates() {
        assertFalse(parseQishuiUserFollowStatus(obj("""{"user":{"id":"987654"},"my_user_state":{"follow_status":0}}"""), "987654"))
        assertFalse(parseQishuiUserFollowStatus(obj("""{"user":{"id":"987654"},"my_user_state":{"follow_status":3}}"""), "987654"))
        assertTrue(parseQishuiUserFollowStatus(obj("""{"user":{"id":"987654"},"my_user_state":{"follow_status":1}}"""), "987654"))

        requireQishuiArtistFollowAck(
            obj("""{"status_info":{"log_id":"ok"},"collect_artist_status":{"123456":1},"artist_ids":["123456"]}"""),
            QishuiArtistFollowTarget.Artist("123456"),
            desired = true,
        )
        requireQishuiArtistFollowAck(
            obj("""{"status_info":{"log_id":"ok"},"deleted_artist_status":{"123456":0},"deleted_artists":["123456"]}"""),
            QishuiArtistFollowTarget.Artist("123456"),
            desired = false,
        )
        requireQishuiArtistFollowAck(
            obj("""{"status_info":{"log_id":"ok"},"user_id":"987654","follow_status":1}"""),
            QishuiArtistFollowTarget.User("987654"),
            desired = true,
        )
        assertThrows(IllegalStateException::class.java) {
            requireQishuiArtistFollowAck(
                obj("""{"status_info":{"log_id":"ok"},"collect_artist_status":{"123456":0}}"""),
                QishuiArtistFollowTarget.Artist("123456"),
                desired = true,
            )
        }
    }
}
