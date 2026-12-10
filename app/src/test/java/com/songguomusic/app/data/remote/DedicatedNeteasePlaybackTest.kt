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
}
