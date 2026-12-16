package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQualityAvailability
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqHasPlaybackPayFlag
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.player.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlaybackEntitlementTest {
    private val songMid = "003TestSongKey"
    private val mediaMid = "002TestFileKey"
    private val standard = "M500$mediaMid.mp3"
    private val aac = "C400$mediaMid.m4a"
    private val high = "M800$mediaMid.mp3"
    private val base = "https://audio.example.invalid/"
    private val account = "42"
    private val onlyVip = "该歌曲仅限绿钻会员收听"
    private val track = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement("""{
        "mid":"$songMid", "name":"测试曲目", "file":{"media_mid":"$mediaMid"},
        "pay":{"pay_month":1,"price_track":200,"pay_play":1,"pay_down":1}
    }""").jsonObject)).copy(remoteStreamUrl = base + "old", remoteHeaders = mapOf("X-Test" to "old"), isTrial = true)
        .withPlaybackQuality(PlaybackQuality.HIGH, PlaybackQuality.HIGH)
        .withPlaybackQualityAvailability(listOf(PlaybackQuality.HIGH), listOf(PlaybackQuality.LOSSLESS))

    // URLs, account IDs and readable denial texts below are offline test fixtures.
    private fun row(file: String? = standard, mid: String? = songMid, result: Int? = 1,
                    tip: String = "", full: String = "", preview: String = "") = buildJsonObject {
        file?.let { put("filename", it) }
        mid?.let { put("songmid", it) }
        result?.let { put("result", it) }
        put("tips", tip)
        put("purl", full)
        put("opi30surl", preview)
    }

    private fun resolve(
        vararg rows: JsonObject,
        requested: PlaybackQuality = PlaybackQuality.STANDARD,
        selected: Song = track,
        expectedUin: String? = account,
        returnedUin: String? = account,
        dataCode: Int? = 0,
        verify: Int? = null,
        requestCode: Int = 0,
        envelopeCode: Int = 0,
    ): RemoteMusicRepository.PlaybackResolution {
        val data = buildJsonObject {
            returnedUin?.let { put("uin", it) }
            dataCode?.let { put("retcode", it) }
            verify?.let { put("verify_type", it) }
            put("sip", JsonArray(listOf(JsonPrimitive(base))))
            put("midurlinfo", JsonArray(rows.toList()))
        }
        val packet = buildJsonObject {
            put("code", envelopeCode)
            put("req_0", buildJsonObject { put("code", requestCode); put("data", data) })
        }
        return parseQqPlaybackResponse(selected, requested, qqPlaybackCandidates(requested), packet, expectedUin)
    }

    private fun assertOrdinaryFailure(result: RemoteMusicRepository.PlaybackResolution) {
        assertNull(result.song)
        assertNull(result.observedSong)
        assertFalse(result.vipRequired)
        assertFalse(result.message.isNullOrBlank())
    }

    @Test fun publicStandardDenialWithNoReasonDoesNotIdentifySubscriptionRights() {
        val mp3 = row(result = 104003)
        val m4a = row(file = aac, result = 104003)
        assertTrue(track.qqHasPlaybackPayFlag())
        val guest = resolve(mp3, m4a, expectedUin = "0", returnedUin = "")
        assertOrdinaryFailure(guest)
        assertTrue(guest.message.orEmpty().contains("登录"))
        // A logged-in ordinary account can still have bought this track. The same ambiguous rows stay unclassified.
        assertOrdinaryFailure(resolve(mp3, m4a))
        assertOrdinaryFailure(resolve(row(result = 0)))
    }

    @Test fun explicitStandardRestrictionReturnsTheOriginalRecordingWithoutItsPreviousStream() {
        val result = resolve(row(tip = onlyVip), row(file = aac))
        assertTrue(result.vipRequired)
        assertNull(result.song)
        val observed = requireNotNull(result.observedSong)
        assertEquals(track.stableKey, observed.stableKey)
        assertEquals(track.source, observed.source)
        assertEquals(mediaMid, observed.platformData["media_mid"])
        assertTrue(observed.qqHasPlaybackPayFlag())
        assertNull(observed.remoteStreamUrl)
        assertNull(observed.resolvedPlaybackQuality)
        assertTrue(observed.remoteHeaders.isEmpty())
        assertFalse(observed.isTrial)
    }

    @Test fun dedicatedDenialFeedsQueueGracePeriodWithoutPublishingPrimaryBadge() = runBlocking {
        val first = track.copy(platformData = track.platformData - "pay_play" - "pay_month" - "price_track" - "pay_down")
        val queue = listOf(first, first.copy(id = 99, remoteId = "other", platformData = mapOf("songmid" to "other")))
        val badges = QqPlaybackBadgeObservations()
        val session = PlatformSession(MusicSource.QQ, true, true, account, credentialGeneration = "gen")
        val identity = PlaybackRequestIdentity(first, PlaybackQuality.STANDARD, true,
            PlaybackAuthorizationScope(account, "fixture", null, true, null, null, dedicated = true))
        val snapshot = RemoteMusicRepository.PlaybackResolutionSnapshot(identity, account, "fixture", null, "gen", false, null, true)
        val denied = resolve(row(tip = onlyVip), row(file = aac), selected = first)
        val result = denied.qqPlaybackResult(snapshot, badges)
        assertTrue(result.vipRequired)
        assertTrue(requireNotNull(result.qqVipDeniedMetadata(first, queue)).qqHasPlaybackPayFlag())
        var elapsed = 0L
        var notices = 0
        val next = QqVipQueueAdvance().nextAfterDenial("a", listOf("a", "b"), { 0 }, { true },
            PlayMode.LIST_LOOP, ShuffleQueueNavigator(kotlin.random.Random(1)), { notices++ }, { elapsed += it })
        assertEquals(3000L, elapsed)
        assertEquals(1, notices)
        assertEquals(1, next)
        val rows = badges.applyTo(flowOf(queue), flowOf(session))
        assertEquals(queue, rows.first())
        val main = RemoteMusicRepository.PlaybackResolutionSnapshot(identity, account, "fixture", null, "gen", false, null, false)
        denied.qqPlaybackResult(main, badges)
        assertTrue(rows.first().first().qqHasPlaybackPayFlag())
    }

    @Test fun optionalEchoesAreUnnecessaryForAnUnambiguousSingleSongStandardRequest() {
        val onlyStandard = row(file = null, mid = null, tip = "播放该歌曲需开通VIP会员。")
        assertTrue(resolve(onlyStandard, returnedUin = null, dataCode = null).vipRequired)
        assertTrue(resolve(row(file = null, tip = onlyVip), row(file = aac), dataCode = null).vipRequired)
        assertTrue(resolve(row(tip = "当前账号没有该歌曲的VIP播放权限")).vipRequired)
        assertOrdinaryFailure(resolve(onlyStandard, requested = PlaybackQuality.HIGH))
    }

    @Test fun mismatchedRecordingFileAccountAndUnusableCredentialsCannotProveDenial() {
        assertOrdinaryFailure(resolve(row(mid = "003OtherMID", tip = onlyVip)))
        assertOrdinaryFailure(resolve(row(file = "M500003OtherFile.mp3", tip = onlyVip)))
        assertOrdinaryFailure(resolve(row(tip = onlyVip), returnedUin = "43"))
        assertOrdinaryFailure(resolve(row(tip = onlyVip), returnedUin = "0"))
        assertOrdinaryFailure(resolve(row(tip = onlyVip), expectedUin = null, returnedUin = null))
        assertOrdinaryFailure(resolve(row(file = high, tip = onlyVip), requested = PlaybackQuality.HIGH))
        assertOrdinaryFailure(resolve(row(result = 0, tip = onlyVip)))
        assertOrdinaryFailure(resolve(row(result = null, tip = onlyVip)))
    }

    @Test fun authorizedFullStreamWinsForABadgedSongEvenWithAnotherDenialAndPreview() {
        val result = resolve(row(tip = onlyVip, preview = "preview.m4a"),
            row(file = high, result = 0, full = "full.mp3"), requested = PlaybackQuality.HIGH)
        val song = requireNotNull(result.song)
        assertEquals(base + "full.mp3", song.remoteStreamUrl)
        assertFalse(song.isTrial)
        assertFalse(result.vipRequired)
        assertEquals(PlaybackQuality.HIGH, song.resolvedPlaybackQuality)
        assertEquals(track.stableKey, song.stableKey)
        assertTrue(song.remoteHeaders.isEmpty())
    }

    @Test fun freeListeningWithPaidDownloadUsesTheGrantedStandardFileWhenHigherTiersAreUnavailable() {
        val selected = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement("""{
            "mid":"$songMid", "name":"Test recording", "file":{"media_mid":"$mediaMid"},
            "pay":{"pay_play":0,"pay_down":1}
        }""").jsonObject))
        for (file in listOf(standard, aac)) {
            val result = resolve(row(file = "F000$mediaMid.flac", tip = "仅限会员收听无损音质"),
                row(file = high, preview = "sample.m4a"), row(file = file, result = 0, full = "full/$file"),
                selected = selected, requested = PlaybackQuality.LOSSLESS)
            val playable = requireNotNull(result.song)
            assertEquals(selected.stableKey, playable.stableKey)
            assertEquals(base + "full/$file", playable.remoteStreamUrl)
            assertEquals(PlaybackQuality.STANDARD, playable.resolvedPlaybackQuality)
            assertFalse(playable.qqHasPlaybackPayFlag())
            assertFalse(playable.isTrial)
            assertFalse(result.vipRequired)
        }
    }

    @Test fun previewCanAccompanyAFullTrackDenialAndNeverBecomesFullPlayback() {
        for (entry in listOf(row(tip = onlyVip, preview = "sample.m4a"),
                row(result = 0, full = "sample.m4a", preview = "sample.m4a"))) {
            val result = resolve(entry)
            val song = requireNotNull(result.song)
            assertEquals(base + "sample.m4a", song.remoteStreamUrl)
            assertTrue(song.isTrial)
            assertFalse(result.vipRequired)
        }
        assertOrdinaryFailure(resolve(row(preview = "?token")))
        assertOrdinaryFailure(resolve(row(mid = "003OtherMID", preview = "sample.m4a")))
    }

    @Test fun oldRowsCanStillSupplyAnAuthorizedAddressWithoutFilenameOrAccountEcho() {
        val result = resolve(row(file = null, mid = null, result = null, full = "standard.mp3"),
            returnedUin = null, dataCode = null)
        assertEquals(base + "standard.mp3", result.song?.remoteStreamUrl)
        assertEquals(PlaybackQuality.STANDARD, result.song?.resolvedPlaybackQuality)
        assertFalse(result.vipRequired)
    }

    @Test fun purchaseRegionRightsLoginAndHigherQualityRetainOrdinaryFeedback() {
        for (reason in listOf("请购买数字专辑后播放", "该歌曲在当前地区不可播放", "版权方暂未授权播放",
                "登录已过期，请重新登录", "开通会员可下载", "仅限会员收听无损音质")) {
            val result = resolve(row(tip = reason))
            assertOrdinaryFailure(result)
            assertEquals(reason, result.message)
        }
        val purchase = "请购买该单曲后播放"
        val conflicting = resolve(row(tip = onlyVip), row(file = aac, tip = purchase))
        assertOrdinaryFailure(conflicting)
        assertEquals(purchase, conflicting.message)
    }

    @Test fun failedOrUnverifiedEnvelopesCannotReturnAnAddressOrClassifyAnEntitlement() {
        val full = row(result = 0, full = "full.mp3")
        val denied = row(file = aac, tip = onlyVip)
        assertOrdinaryFailure(resolve(full, denied, envelopeCode = 1))
        assertOrdinaryFailure(resolve(full, denied, requestCode = 1))
        assertOrdinaryFailure(resolve(full, denied, dataCode = 1))
        assertOrdinaryFailure(resolve(full, denied, verify = 1))
        assertOrdinaryFailure(resolve(full, returnedUin = "43"))
        assertOrdinaryFailure(parseQqPlaybackResponse(track, PlaybackQuality.STANDARD,
            qqPlaybackCandidates(PlaybackQuality.STANDARD), JsonObject(emptyMap()), account))
    }

    @Test fun verifiedCatalogChangesUpdateTheBadgeOnOrdinaryFailureWithoutLeakingOldTransport() {
        val selected = track.copy(platformData = track.platformData - "pay_play")
        val failure = resolve(row(result = 104003))
        for (paid in listOf(false, true)) {
            val detail = track.copy(externalPlaybackUri = base + "old-external",
                platformData = track.platformData + ("pay_play" to if (paid) "1" else "0"))
            val old = if (paid) selected else track
            val result = finishQqPlaybackResolution(old, detail, failure, sameCredentials = true)
            val observed = requireNotNull(result.observedSong)
            assertEquals(old.stableKey, observed.stableKey)
            assertEquals(paid, observed.qqHasPlaybackPayFlag())
            assertEquals(failure.message, result.message)
            assertNull(result.song)
            assertFalse(result.vipRequired)
            assertNull(observed.remoteStreamUrl)
            assertNull(observed.externalPlaybackUri)
            assertTrue(observed.remoteHeaders.isEmpty())
            assertFalse(observed.isTrial)
            assertNull(observed.resolvedPlaybackQuality)
            assertFalse(observed.hasPlaybackQualityAvailability)
        }
        assertSame(failure, finishQqPlaybackResolution(track, track, failure, sameCredentials = true))
        assertSame(failure, finishQqPlaybackResolution(track, selected, failure, sameCredentials = true))
        val wrongTrack = track.copy(remoteId = "003OtherMID", platformData = track.platformData + ("songmid" to "003OtherMID"))
        assertSame(failure, finishQqPlaybackResolution(selected, wrongTrack, failure, sameCredentials = true))
        for (definitive in listOf(resolve(row(result = 0, full = "full.mp3")), resolve(row(tip = onlyVip)),
                resolve(row(preview = "trial.m4a")))) {
            assertSame(definitive, finishQqPlaybackResolution(selected, track, definitive, sameCredentials = true))
            assertOrdinaryFailure(finishQqPlaybackResolution(selected, track, definitive, sameCredentials = false))
        }
        assertOrdinaryFailure(finishQqPlaybackResolution(selected, track, failure, sameCredentials = false))
    }

    @Test fun knownOrdinaryMembershipRequiresExplicitCurrentIdentityFlags() {
        fun status(identity: String?, code: Int = 0, requestCode: Int = 0): Pair<Boolean, Boolean> {
            val fields = identity?.let { "\"identity\":$it" }.orEmpty()
            return qqMusicVipState(Json.parseToJsonElement("""{"code":$code,"req":{"code":$requestCode,"data":{$fields}}}""").jsonObject)
        }
        assertEquals(true to false, status("""{"HugeVip":0,"LMFlag":"0"}"""))
        assertEquals(true to true, status("""{"LMFlag":1}"""))
        assertEquals(true to true, status("""{"HugeVip":true,"LMFlag":0}"""))
        for (identity in listOf(null, "{}", "[]", """{"LMFlag":false}""", """{"HugeVip":0,"LMFlag":"unknown"}""")) {
            assertEquals(false to false, status(identity))
        }
        assertEquals(false to false, status("""{"HugeVip":1}""", code = 1))
        assertEquals(false to false, status("""{"HugeVip":1}""", requestCode = 1))
    }
}
