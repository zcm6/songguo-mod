package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import com.songguomusic.app.ui.screens.playlist.canDeletePlatformPlaylist
import com.songguomusic.app.ui.screens.playlist.canEditPlatformPlaylist
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BodianProtocolAndCheckInTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun bodianAuthCookieRoundTripPreservesUnicodeAndSpecialCharacters() {
        val original = BodianAuth(
            uid = "1029384756",
            token = "abc+def/123=456&xyz",
            devId = "0123456789abcdef0123456789abcdef",
            nickname = "波点 乐迷+VIP",
            avatarUrl = "http://img.kuwo.cn/avatar/u1.webp?size=240",
            vipType = 1,
            vipKnown = true,
        )
        val cookie = bodianSessionCookie(original)
        val parsed = parseBodianAuth(cookie)
        assertNotNull(parsed)
        assertEquals(original.uid, parsed!!.uid)
        assertEquals(original.token, parsed.token)
        assertEquals(original.devId, parsed.devId)
        assertEquals(original.nickname, parsed.nickname)
        assertEquals("https://img.kuwo.cn/avatar/u1.jpg?size=240", parsed.avatarUrl)
        assertEquals(1, parsed.vipType)
        assertTrue(parsed.vipKnown)
        assertTrue(parsed.isValid)
    }

    @Test
    fun parseBodianAuthRejectsIncompleteOrNonNumericUid() {
        assertNull(parseBodianAuth(""))
        assertNull(parseBodianAuth("uid=0; token=abc; devid=123"))
        assertNull(parseBodianAuth("uid=abc; token=xyz; devid=123"))
        assertNull(parseBodianAuth("uid=12345; token=; devid=123"))
        assertNull(parseBodianAuth("uid=12345; token=xyz"))
    }

    @Test
    fun bodianArtworkUrlUpgradesSchemeConvertsWebpAndRejectsUnsafeSchemes() {
        assertEquals("https://img.kuwo.cn/cover/a.jpg", bodianArtworkUrl("http://img.kuwo.cn/cover/a.webp"))
        assertEquals("https://img.kuwo.cn/cover/a.jpg?w=500", bodianArtworkUrl("//img.kuwo.cn/cover/a.WEBP?w=500"))
        assertEquals("https://img.kuwo.cn/cover/a.png", bodianArtworkUrl("https://img.kuwo.cn/cover/a.png"))
        assertEquals("", bodianArtworkUrl("javascript:alert(1)"))
        assertEquals("", bodianArtworkUrl("https://user:pass@img.kuwo.cn/a.jpg"))
    }

    @Test
    fun bodianPlaylistIdCodecHandlesPrefixedAndNumericIds() {
        assertEquals("pl-5-987654", bodianPlaylistId(BODIAN_SOURCE_OWN, "987654"))
        assertEquals(ParsedBodianPlaylistId(5, "987654"), parseBodianPlaylistId("pl-5-987654"))
        assertEquals(ParsedBodianPlaylistId(0, "123456"), parseBodianPlaylistId("123456"))
        assertTrue(isBodianPublicPlaylistId("pl-4-32100"))
        assertNull(parseBodianPlaylistId("pl-5-abc"))
        assertNull(parseBodianPlaylistId("0"))
    }

    @Test
    fun parseBodianSongArtistAlbumPlaylistAndCommentProduceValidModels() {
        val songWire = buildJsonObject {
            put("id", 228908L)
            put("name", "晴天")
            put("artist", "周杰伦")
            put("artistId", 336L)
            put("album", "叶惠美")
            put("albumId", 4567L)
            put("albumPic", "http://img.kuwo.cn/album/4567.webp")
            put("duration", 269)
            put("artists", buildJsonArray {
                add(buildJsonObject {
                    put("id", 336L)
                    put("name", "周杰伦")
                    put("pic", "http://img.kuwo.cn/artist/336.webp")
                })
            })
        }
        val song = parseBodianSong(songWire)
        assertNotNull(song)
        assertEquals(MusicSource.BODIAN, song!!.source)
        assertEquals("228908", song.remoteId)
        assertEquals(269_000L, song.durationMs)
        assertEquals("https://img.kuwo.cn/album/4567.jpg", song.remoteArtworkUrl)
        assertEquals(1, song.catalogArtists.size)
        assertEquals("336", song.catalogArtists.single().id)
        assertEquals("4567", song.catalogAlbum?.id)

        val artist = parseBodianArtist(buildJsonObject {
            put("artistId", 336L)
            put("name", "周杰伦")
            put("pic", "http://img.kuwo.cn/artist/336.webp")
            put("songNum", 500)
            put("albumNum", 32)
        })
        assertNotNull(artist)
        assertEquals("336", artist!!.id)
        assertEquals(500, artist.songCount)
        assertEquals(32, artist.albumCount)

        val album = parseBodianAlbum(buildJsonObject {
            put("albumId", 4567L)
            put("name", "叶惠美")
            put("artist", "周杰伦")
            put("artistId", 336L)
            put("pic", "http://img.kuwo.cn/album/4567.webp")
            put("showtime", "2003-07-31")
            put("musicCnt", 11)
        })
        assertNotNull(album)
        assertEquals("4567", album!!.id)
        assertEquals("2003-07-31", album.releaseDate)
        assertEquals(11, album.songCount)

        val playlist = parseBodianPlaylist(
            wire = buildJsonObject {
                put("id", 888999L)
                put("name", "深夜循环")
                put("description", "安静听歌")
                put("musicCnt", 18)
                put("pic", "http://img.kuwo.cn/pl/888999.webp")
            },
            forcedSource = BODIAN_SOURCE_OWN,
            owned = true,
        )
        assertNotNull(playlist)
        assertEquals("pl-5-888999", playlist!!.id)
        assertEquals("安静听歌", playlist.platformData[BODIAN_PLAYLIST_DESC_KEY])
        assertTrue(playlist.owned)
        assertTrue(playlist.writable)

        val comment = parseBodianComment(buildJsonObject {
            put("id", 556677L)
            put("content", "前奏一响青春回来")
            put("likeCount", 99)
            put("like", true)
            put("publishTime", "26-04-01 12:30")
            put("ipProvince", "广东")
            put("userInfo", buildJsonObject {
                put("id", 7788L)
                put("nickname", "松果听众")
                put("headImg", "http://img.kuwo.cn/u/7788.webp")
            })
        })
        assertNotNull(comment)
        assertEquals(556677L, comment!!.id)
        assertEquals("松果听众", comment.user.nickname)
        assertEquals(99L, comment.likedCount)
        assertTrue(comment.liked)
        assertEquals("广东", comment.location)
    }

    @Test
    fun decodeBodianLyricResponseExtractsBase64Lrc() {
        val lrc = "[00:00.00]晴天 - 周杰伦\n[00:12.34]故事的小黄花"
        val encoded = Base64.getEncoder().encodeToString(lrc.toByteArray(Charsets.UTF_8))
        val body = """{"code":200,"data":{"content":"$encoded"}}"""
        assertEquals(lrc, decodeBodianLyricResponse(body, json))
        assertNull(decodeBodianLyricResponse("not-json", json))
    }

    @Test
    fun bodianQualityPlanAndLevelMapCorrectly() {
        assertEquals(listOf(2000, 20000, 320, 128), bodianBitratePlan(PlaybackQuality.LOSSLESS))
        assertEquals(listOf(320, 128), bodianBitratePlan(PlaybackQuality.HIGH))
        assertEquals(listOf(128), bodianBitratePlan(PlaybackQuality.STANDARD))
        assertEquals(PlaybackQuality.LOSSLESS, bodianStreamQualityLevel("flac", 2000L))
        assertEquals(PlaybackQuality.HIGH, bodianStreamQualityLevel("mp3", 320L))
        assertEquals(PlaybackQuality.STANDARD, bodianStreamQualityLevel("mp3", 128L))
    }

    @Test
    fun bodianDailyCheckInClassifierRequiresHttp200AndCode200() {
        val okRoot = buildJsonObject { put("code", 200) }
        val failRoot = buildJsonObject { put("code", -101) }
        assertTrue(classifyBodianDailyCheckInResponse(true, okRoot))
        assertFalse(classifyBodianDailyCheckInResponse(false, okRoot))
        assertFalse(classifyBodianDailyCheckInResponse(true, failRoot))
        assertFalse(classifyBodianDailyCheckInResponse(true, null))
    }

    @Test
    fun kugouDailyCheckInClassifierHandlesSuccessAlreadyClaimedAndFailure() {
        assertTrue(classifyKugouDailyCheckInResponse(true, buildJsonObject {
            put("status", 1)
            put("error_code", 0)
        }))
        assertTrue(classifyKugouDailyCheckInResponse(true, buildJsonObject {
            put("status", 0)
            put("error_code", 131001)
        }))
        assertFalse(classifyKugouDailyCheckInResponse(true, buildJsonObject {
            put("status", 0)
            put("error_code", 20018)
        }))
        assertFalse(classifyKugouDailyCheckInResponse(false, buildJsonObject {
            put("status", 1)
            put("error_code", 0)
        }))
        assertFalse(classifyKugouDailyCheckInResponse(true, JsonObject(emptyMap())))
    }

    @Test
    fun bodianPlaylistDeleteEditGuardsAndSettingsLabelsMatchExpectations() {
        assertTrue(canDeletePlatformPlaylist(MusicSource.BODIAN, "pl-5-12345", emptyMap(), owned = true, writable = true, favorite = false))
        assertFalse(canDeletePlatformPlaylist(MusicSource.BODIAN, "pl-13-12345", emptyMap(), owned = true, writable = true, favorite = true))
        assertFalse(canDeletePlatformPlaylist(MusicSource.BODIAN, "pl-4-12345", emptyMap(), owned = false, writable = false, favorite = false))

        assertTrue(canEditPlatformPlaylist(MusicSource.BODIAN, owned = true, writable = true, favorite = false))
        assertFalse(canEditPlatformPlaylist(MusicSource.BODIAN, owned = true, writable = true, favorite = true))
        assertFalse(canEditPlatformPlaylist(MusicSource.QQ, owned = true, writable = true, favorite = false))

        assertEquals("节能", DisplayRefreshRatePreference.POWER_SAVING_60.label)
    }

    @Test
    fun parseBodianPlaylistAndAlbumReadMusicCountAndMusicPicsFallback() {
        val fondPlaylist = parseBodianPlaylist(
            wire = buildJsonObject {
                put("id", 55001L)
                put("name", "我喜欢的音乐")
                put("musicCount", 42)
                put("pic", "")
                put("musicPics", buildJsonArray {
                    add(JsonPrimitive("http://img4.kuwo.cn/star/albumcover/500/a.webp"))
                })
            },
            forcedSource = BODIAN_SOURCE_OWN,
            owned = true,
            favorite = true,
        )
        assertNotNull(fondPlaylist)
        assertEquals(42, fondPlaylist!!.trackCount)
        assertEquals("https://img4.kuwo.cn/star/albumcover/500/a.jpg", fondPlaylist.artworkUrl)

        val collectedRows = listOf(
            buildJsonObject {
                put("id", 7001L)
                put("name", "华语精选歌单")
                put("sourceType", BODIAN_SOURCE_OTHERS)
                put("musicCount", 88)
                put("pic", "http://img4.kuwo.cn/pl/7001.webp")
            },
            buildJsonObject {
                put("id", 6865L)
                put("albumId", 6865L)
                put("name", "陶喆同名专辑")
                put("artist", "陶喆")
                put("artistId", 451L)
                put("pic", "http://img4.kuwo.cn/star/albumcover/500/6865.jpg")
                put("showtime", "1997-12-06")
                put("sourceType", BODIAN_SOURCE_ALBUM)
                put("musicCount", 15)
            },
        )
        val collectedPlaylist = parseBodianPlaylist(collectedRows[0], forcedSource = BODIAN_SOURCE_OTHERS, owned = false)
        assertEquals(88, collectedPlaylist!!.trackCount)

        val albums = extractBodianCollectedAlbums(collectedRows)
        assertEquals(1, albums.size)
        assertEquals("6865", albums.single().id)
        assertEquals("陶喆同名专辑", albums.single().name)
        assertEquals(15, albums.single().songCount)
        assertEquals("1997-12-06", albums.single().releaseDate)
    }

    @Test
    fun parseBodianDailySongsSupportsAiPlaylistDetailAndDiscoverModuleFallback() {
        val aiDetail = buildJsonObject {
            put("title", "潮趣日推")
            put("bigTitle", "Daily Songs")
            put("musicList", buildJsonArray {
                add(buildJsonObject {
                    put("id", 231323L)
                    put("name", "我怀念的")
                    put("artist", "孙燕姿")
                    put("album", "逆光")
                    put("duration", 289)
                })
                add(buildJsonObject {
                    put("id", 228908L)
                    put("name", "晴天")
                    put("artist", "周杰伦")
                    put("album", "叶惠美")
                    put("duration", 269)
                })
            })
        }
        val primary = parseBodianDailySongsPayload(aiDetail)
        assertEquals(2, primary.size)
        assertEquals("我怀念的", primary[0].title)
        assertEquals("晴天", primary[1].title)

        val moduleFallback = buildJsonObject {
            put("moduleName", "个性化歌单")
            put("songList", buildJsonArray {
                add(buildJsonObject {
                    put("id", 0)
                    put("title", "潮趣日推")
                    put("songs", buildJsonArray {
                        add(buildJsonObject {
                            put("id", 663825756L)
                            put("name", "Daily Track")
                            put("artist", "QRIXX")
                            put("duration", 120)
                        })
                    })
                })
            })
        }
        val fallback = parseBodianDailySongsPayload(moduleFallback)
        assertEquals(1, fallback.size)
        assertEquals("663825756", fallback.single().remoteId)
    }

    @Test
    fun decodeBodianLyricsPayloadDecodesKuwoWordTimingsIntoKrc() {
        val raw = "[kuwo:115]\n[offset:0]\n[00:16.766]<1344,-1344>我<3374,-686>问<6622,126>为<8288,4956>什<12614,3962>么"
        val encoded = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        val body = """{"code":200,"data":{"content":"$encoded"}}"""
        val decoded = decodeBodianLyricsPayload(body, json)
        assertNotNull(decoded)
        assertTrue(decoded!!.plainLrc.contains("[00:16.766]我问为什么"))
        assertFalse(decoded.plainLrc.contains("<1344"))
        val krc = decoded.wordTimedKrc
        assertNotNull(krc)
        assertTrue(WordTimedLyricsParser.containsWordTimings(krc!!, LyricWordTimingFormat.KRC))
        val lines = WordTimedLyricsParser.parse(krc, LyricWordTimingFormat.KRC)
        assertEquals(1, lines.size)
        assertEquals("我问为什么", lines.single().text)
        assertEquals(5, lines.single().words.size)
        assertEquals(16_766L, lines.single().words[0].timeMs)
        assertEquals(192L, lines.single().words[0].durationMs)
        assertEquals(16_766L + 192L, lines.single().words[1].timeMs)
        assertEquals(290L, lines.single().words[1].durationMs)
    }

    @Test
    fun bodianPlaylistPaginationSurvivesPartialIntermediatePagesAndLargePlaylists() {
        // Real observed bug: pn=9 of a 1,393-track Bodian playlist returned 99 rows (1 deleted track
        // filtered after SQL LIMIT/OFFSET) while pages 10..14 still held 493 valid tracks.
        assertTrue(
            shouldContinueBodianPlaylistPagination(
                pageNum = 9,
                pageSize = 100,
                rawBatchSize = 99,
                totalCount = 1393,
                previousPageIds = (801L..900L).toList(),
                currentPageIds = (901L..999L).toList(),
            ),
        )
        // Playlists exceeding the old 500/1000 cap continue cleanly past page 10.
        assertTrue(
            shouldContinueBodianPlaylistPagination(
                pageNum = 11,
                pageSize = 100,
                rawBatchSize = 100,
                totalCount = 1393,
                previousPageIds = (1001L..1100L).toList(),
                currentPageIds = (1101L..1200L).toList(),
            ),
        )
        // Stop cleanly once pageNum * pageSize reaches totalCount.
        assertFalse(
            shouldContinueBodianPlaylistPagination(
                pageNum = 14,
                pageSize = 100,
                rawBatchSize = 93,
                totalCount = 1393,
                previousPageIds = (1201L..1300L).toList(),
                currentPageIds = (1301L..1393L).toList(),
            ),
        )
        // Guard against endpoints that ignore pn and repeat the previous page identically.
        assertFalse(
            shouldContinueBodianPlaylistPagination(
                pageNum = 2,
                pageSize = 100,
                rawBatchSize = 100,
                totalCount = 300,
                previousPageIds = listOf(1L, 2L, 3L),
                currentPageIds = listOf(1L, 2L, 3L),
            ),
        )
        // Stop immediately on empty page or unknown-total partial page.
        assertFalse(
            shouldContinueBodianPlaylistPagination(
                pageNum = 2,
                pageSize = 100,
                rawBatchSize = 0,
                totalCount = 500,
                previousPageIds = listOf(1L, 2L),
                currentPageIds = emptyList(),
            ),
        )
        assertTrue(
            shouldContinueBodianPlaylistPagination(
                pageNum = 1,
                pageSize = 100,
                rawBatchSize = 100,
                totalCount = null,
                previousPageIds = emptyList(),
                currentPageIds = (1L..100L).toList(),
            ),
        )
        assertFalse(
            shouldContinueBodianPlaylistPagination(
                pageNum = 2,
                pageSize = 100,
                rawBatchSize = 42,
                totalCount = null,
                previousPageIds = (1L..100L).toList(),
                currentPageIds = (101L..142L).toList(),
            ),
        )
    }
}
