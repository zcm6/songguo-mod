package com.songguomusic.app.ui.screens.immersive

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QishuiPlaybackSession
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.*
import com.songguomusic.app.player.PlaybackHttpRequest
import com.songguomusic.app.visual.emily.emilyAllowsFileAnalysis
import org.junit.Assert.*
import org.junit.Test

class ImmersiveAnalysisAuthorityTest {
    private val tracker = EmilyAnalysisAuthorityTracker()
    private val primary = analysisSourceScope("QISHUI", "main", "7", true, true)
    private val deadline = System.currentTimeMillis() + 600_000L

    @Test fun sameNeteaseIdAndRightsWithNewCookieAdvanceEpoch() {
        val session = NeteaseSession(NeteaseSessionProfile(42, "n", vipType = 11,
            svipKnown = true, svipActive = true, svipExpireTime = deadline), "fixture-A")
        fun authority(current: NeteaseSession) = tracker.update(listOf(effectiveNeteaseAnalysisScope(
            analysisSourceScope("NETEASE", null), DedicatedPlaybackPolicyKey.from(true, current))))
        val before = authority(session)
        assertTrue("NETEASE" in before.knownSources)
        assertEquals(before, authority(session.copy(profile = session.profile.copy(nickname = "changed"))))
        assertTrue(authority(session.copy(cookie = "fixture-B")).epoch > before.epoch)
    }

    @Test fun qishuiCredentialAndRightsChangesInvalidateFileAnalysisWithoutMainAccountNoise() {
        val active = QishuiDedicatedPlaybackPolicyKey(true, "42", "fingerprint-A", 1, true, deadline)
        val inactive = QishuiDedicatedPlaybackPolicyKey.from(false, null)
        val expired = QishuiDedicatedPlaybackPolicyKey.from(true, null)
        assertSame(primary, effectiveQishuiAnalysisScope(primary, inactive))
        assertSame(primary, effectiveQishuiAnalysisScope(primary, expired))
        assertEquals(effectiveQishuiAnalysisScope(primary, active),
            effectiveQishuiAnalysisScope(analysisSourceScope("QISHUI", null), active))
        var epoch = 0L
        for (policy in listOf(inactive, active, active.copy(cookieFingerprint = "fingerprint-B"),
            active.copy(vipType = 2), active.copy(vipKnown = false), active.copy(vipExpireTime = 1L),
            active, expired, active, inactive)) {
            val scope = effectiveQishuiAnalysisScope(primary, policy)
            val current = tracker.update(listOf(scope))
            assertTrue(current.epoch > epoch)
            epoch = current.epoch
            assertEquals(policy.vipKnown != false && policy.vipExpireTime != 1L, "QISHUI" in current.knownSources)
            if (policy == active) assertEquals(deadline, current.rightsDeadlineMs)
        }
    }

    @Test fun qqDedicatedAuthorityIgnoresPrimaryChangesAndAdvancesOnCredentialAndVipChanges() {
        val main = analysisSourceScope("QQ", "primary", "42", true, true)
        val active = QqDedicatedPlaybackPolicyKey(true, "42", "a", 1, true)
        assertSame(main, effectiveQqAnalysisScope(main, active.copy(enabled = false)))
        assertEquals(effectiveQqAnalysisScope(main, active), effectiveQqAnalysisScope(analysisSourceScope("QQ", null), active))
        var epoch = 0L
        for (policy in listOf(active, active.copy(cookieFingerprint = "b"), active, active.copy(vipType = 0),
            active.copy(vipKnown = false), QqDedicatedPlaybackPolicyKey.from(true, null))) {
            val authority = tracker.update(listOf(effectiveQqAnalysisScope(main, policy)))
            assertTrue(authority.epoch > epoch)
            assertEquals(policy.vipKnown != false, "QQ" in authority.knownSources)
            epoch = authority.epoch
        }
    }

    @Test fun dedicatedMarkerNeverOverridesProtectedStreamBoundary() {
        val url = "https://fixture.douyinvod.com/sample.m4a"
        val plain = Song(82001, "test", "artist", "", 0, 198000, null, 0, 0, MusicSource.QISHUI,
            remoteId = "82001", remoteStreamUrl = url, platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"))
        val grant = requireNotNull(QishuiPlaybackSession.forResponse(plain, url,
            "000102030405060708090a0b0c0d0e0f", "mL8T+FqxEf1fsBDgaZkS5WyZEeVtnxfmRakK50SrCOBDpgAAAAA=", deadline))
        assertTrue(emilyAllowsFileAnalysis(plain.stableKey, false, null, plain))
        assertFalse(emilyAllowsFileAnalysis(plain.stableKey, false, null, plain.copy(qishuiPlayback = grant)))
        assertFalse(emilyAllowsFileAnalysis(plain.stableKey, false, PlaybackHttpRequest(emptyMap(), grant), plain))
    }
}
