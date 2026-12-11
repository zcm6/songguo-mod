package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DedicatedNeteasePlaybackTest {
    private fun account(id: Long, svip: Boolean) = NeteaseSession(
        NeteaseSessionProfile(id, "user-$id", svipKnown = true, svipActive = svip),
        UUID.randomUUID().toString(),
    )

    @Test fun freeSongUsesDedicatedAccountBeforeAnyPrimaryLookup() = runBlocking {
        val main = account(12, false)
        val source = account(34, true)
        val free = Song(7, "歌名", "歌手", "专辑", 2, 180_000, null, 0, 1, MusicSource.NETEASE)
        val route = NeteasePlaybackSession.choose(source) { error("主账号不应参与直链解析") }
        val requested = PlaybackQuality.LOSSLESS
        val attempt = prepareNeteasePlayback(free, requested, false, { error("完整目标音质无需补查") }) {
            val tier = if (route.account === main) "standard" else "lossless"
            assertEquals(requested, it)
            NeteasePlaybackResponse(listOf(NeteasePlaybackData(id = 7, code = 200, type = "flac",
                level = tier, url = "https://example.invalid/audio")))
        }
        assertTrue(route.dedicated)
        assertEquals("lossless", attempt.responseFor(requested)!!.getOrThrow().data.single().level)
        assertNull(neteaseSvipSwitchFailure(PlaybackQuality.JYMASTER, route.account?.knownSvip()))
        assertNotNull(neteaseSvipSwitchFailure(PlaybackQuality.JYMASTER, main.knownSvip()))
        assertSame(main, NeteasePlaybackSession.choose(null) { main }.account)
    }

    @Test fun scopesChangeAcrossAccountSwitchToggleAndEntitlement() {
        val source = account(2, true)
        fun scope(dedicated: Boolean, account: NeteaseSession) = PlaybackAuthorizationScope(
            account.profile.userId.toString(), account.cookie, account.knownSvip(), true, null, null, dedicated)
        assertNotEquals(scope(true, source), scope(false, source))
        assertNotEquals(scope(true, source), scope(true, account(3, true)))
        assertNotEquals(scope(true, source), scope(true, source.copy(profile = source.profile.copy(svipActive = false))))
        assertFalse(source.toString().contains(source.cookie))
    }

    @Test fun thirtySecondTrialAndMismatchedGrantAreRejectedBeforeTransfer() {
        val full = NeteasePlaybackData(id = 7, code = 200, url = "https://example.invalid/full")
        assertTrue(full.isFullDownloadFor(7))
        assertFalse(full.copy(freeTrialInfo = NeteaseFreeTrialInfo(0, 30_000)).isFullDownloadFor(7))
        assertFalse(full.copy(code = 403).isFullDownloadFor(7))
        assertFalse(full.copy(url = null).isFullDownloadFor(7))
        assertFalse(full.isFullDownloadFor(8))
    }

    @Test fun profileDisplayRefreshDoesNotEmitNewPlaybackPolicyKey() {
        val initial = account(34, true)
        val renamed = initial.copy(
            profile = initial.profile.copy(
                nickname = "新昵称",
                avatarUrl = "https://example.invalid/new-avatar.jpg",
            ),
        )
        val keyBefore = DedicatedPlaybackPolicyKey.from(enabled = true, session = initial)
        val keyAfterDisplayOnly = DedicatedPlaybackPolicyKey.from(enabled = true, session = renamed)
        assertEquals(keyBefore, keyAfterDisplayOnly)

        val keyAfterEntitlementChange = DedicatedPlaybackPolicyKey.from(
            enabled = true,
            session = initial.copy(profile = initial.profile.copy(svipActive = false)),
        )
        assertNotEquals(keyBefore, keyAfterEntitlementChange)

        val keyAfterCookieRotation = DedicatedPlaybackPolicyKey.from(
            enabled = true,
            session = initial.copy(cookie = UUID.randomUUID().toString()),
        )
        assertNotEquals(keyBefore, keyAfterCookieRotation)
        assertNotEquals(keyBefore, DedicatedPlaybackPolicyKey.from(enabled = false, session = initial))
    }

    @Test fun dedicatedRefreshOutcomeDistinguishesRefreshedExpiredAndNetworkUnavailable() = runBlocking {
        val current = account(34, true)
        var expiredCalls = 0
        var savedProfile: NeteaseSessionProfile? = null

        val offline = resolveDedicatedRefreshOutcome(
            current = current,
            fetchProfile = { throw java.io.IOException("offline") },
            currentCookie = { current.cookie },
            onSave = { _, p -> savedProfile = p },
            onExpire = { expiredCalls++ },
        )
        assertEquals(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE, offline)
        assertEquals(0, expiredCalls)
        assertNull(savedProfile)

        val expired = resolveDedicatedRefreshOutcome(
            current = current,
            fetchProfile = { null },
            currentCookie = { current.cookie },
            onSave = { _, p -> savedProfile = p },
            onExpire = { expiredCalls++ },
        )
        assertEquals(DedicatedRefreshOutcome.EXPIRED, expired)
        assertEquals(1, expiredCalls)

        val refreshedProfile = current.profile.copy(nickname = "已刷新")
        val refreshed = resolveDedicatedRefreshOutcome(
            current = current,
            fetchProfile = { refreshedProfile },
            currentCookie = { current.cookie },
            onSave = { _, p -> savedProfile = p },
            onExpire = { expiredCalls++ },
        )
        assertEquals(DedicatedRefreshOutcome.REFRESHED, refreshed)
        assertEquals("已刷新", savedProfile?.nickname)
        assertEquals(1, expiredCalls)

        assertEquals(
            DedicatedRefreshOutcome.NOT_CONFIGURED,
            resolveDedicatedRefreshOutcome(null, { error("unused") }, { null }, { _, _ -> }, {}),
        )
    }
}
