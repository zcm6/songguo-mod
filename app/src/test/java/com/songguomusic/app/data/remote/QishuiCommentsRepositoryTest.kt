package com.songguomusic.app.data.remote

import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiCommentsRepositoryTest {
    @Test fun parsesCommentsWithVipAndArtistBadgesAndPagination() {
        val page1Json = Json.parseToJsonElement(
            """{
                "status_info": {"status_code": 0, "log_id": "abc"},
                "count": 42,
                "cursor": "20",
                "has_more": true,
                "comments": [
                    {
                        "id": "70001",
                        "content": "很好听",
                        "count_digged": 15,
                        "time_created": 1700000000,
                        "user_digged": true,
                        "user": {
                            "nickname": "听众甲",
                            "is_vip": true,
                            "vip_stage": "svip",
                            "url_avatar": {"urls": ["https://p3.douyinpic.com/img/avatar1.jpg"]}
                        }
                    },
                    {
                        "id": "70002",
                        "content": "谢谢大家支持",
                        "count_digged": 99,
                        "time_created": 1700000100,
                        "user_digged": false,
                        "user": {
                            "nickname": "普通昵称",
                            "is_vip": true,
                            "vip_stage": "vip"
                        },
                        "user_artist_info": {
                            "artist_brief": {
                                "name": "原唱歌手",
                                "url_avatar": "https://p3.douyinpic.com/img/artist.jpg"
                            }
                        }
                    }
                ]
            }""",
        ) as JsonObject

        val feed1 = parseQishuiCommentsPage(page1Json, previous = null, songKey = "QISHUI:123")
        assertEquals(2, feed1.comments.size)
        assertEquals(42L, feed1.total)
        assertTrue(feed1.hasMore)
        assertEquals("20", feed1.cursor)

        assertEquals("70001", feed1.comments[0].opaqueId)
        assertEquals("SVIP · 听众甲", feed1.comments[0].user.nickname)
        assertEquals("https://p3.douyinpic.com/img/avatar1.jpg", feed1.comments[0].user.avatarUrl)
        assertEquals(15L, feed1.comments[0].likedCount)
        assertTrue(feed1.comments[0].liked)
        assertEquals(1700000000_000L, feed1.comments[0].time)

        assertEquals("VIP · 原唱歌手", feed1.comments[1].user.nickname)
        assertEquals("https://p3.douyinpic.com/img/artist.jpg", feed1.comments[1].user.avatarUrl)
        assertFalse(feed1.comments[1].liked)

        // Page 2 deduplicates repeated comment IDs and stops when cursor repeats
        val page2Json = Json.parseToJsonElement(
            """{
                "status_info": {"log_id": "def"},
                "count": 42,
                "cursor": "20",
                "has_more": true,
                "comments": [
                    {"id": "70001", "content": "重复项", "user": {"nickname": "听众甲"}},
                    {"id": "70003", "content": "新评论", "user": {"nickname": "听众乙", "is_vip": false, "vip_stage": "svip"}}
                ]
            }""",
        ) as JsonObject
        val feed2 = parseQishuiCommentsPage(page2Json, previous = feed1, songKey = "QISHUI:123")
        assertEquals(3, feed2.comments.size)
        assertEquals("听众乙", feed2.comments[2].user.nickname)
        assertFalse(feed2.hasMore)
    }

    @Test fun validatesCommentTextAndParsesCreatedComment() {
        assertEquals("第一行\n第二行", normalizeQishuiCommentText("  第一行\r\n\n\n第二行  "))
        assertThrows(CatalogLoadException::class.java) { normalizeQishuiCommentText("   ") }
        assertThrows(CatalogLoadException::class.java) { normalizeQishuiCommentText("a".repeat(281)) }
        assertThrows(CatalogLoadException::class.java) { normalizeQishuiCommentText("bad\u0000text") }

        val createdJson = Json.parseToJsonElement(
            """{"status_info":{"log_id":"xyz"},"created_comment":"750000123456"}""",
        ) as JsonObject
        val created = parseQishuiCreatedComment(
            root = createdJson,
            text = "真不错",
            author = "VIP · 测试账号",
            avatarUrl = "https://p3.douyinpic.com/img/me.jpg",
            nowMs = 1710000000_000L,
        )
        assertEquals("750000123456", created.opaqueId)
        assertEquals("真不错", created.content)
        assertEquals("VIP · 测试账号", created.user.nickname)
        assertEquals(0L, created.likedCount)

        val badId = Json.parseToJsonElement("""{"status_info":{"log_id":"xyz"},"created_comment":"0"}""") as JsonObject
        assertThrows(CatalogLoadException::class.java) {
            parseQishuiCreatedComment(badId, "真不错", "测试账号", "", 1710000000_000L)
        }
    }
}
