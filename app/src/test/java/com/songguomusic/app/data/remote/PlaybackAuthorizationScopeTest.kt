package com.songguomusic.app.data.remote

import com.songguomusic.app.util.SuspendingLruCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlaybackAuthorizationScopeTest {
    private fun scope(generation: String?, vip: Int?, owner: String? = "account") = PlaybackAuthorizationScope(
        primaryAccount = owner, primaryCookie = null, primarySvip = null,
        privateEnabled = false, privateAccount = null, privateCookie = null,
        platformCredentialGeneration = generation, platformVipType = vip,
    )

    @Test fun playbackCacheSeparatesLoginGenerationsAndKnownEntitlements() {
        val original = scope("first", 1)
        assertEquals(original, scope("first", 1))
        assertEquals(original.hashCode(), scope("first", 1).hashCode())
        assertNotEquals(original, scope("second", 1))
        assertNotEquals(original, scope("first", 0))
        assertNotEquals(original, scope("first", null))
        assertNotEquals(original, scope("first", 1, owner = "other"))
    }

    @Test fun failedRefreshCannotRestoreAnEvictedStreamOnTheNextPlay() = runBlocking {
        val cache = SuspendingLruCache<Pair<String, String>, String>(capacity = 4, maxAgeMs = 180_000L)
        val high = "current" to "high"
        val standard = "current" to "standard"
        val neighbor = "neighbor" to "standard"
        cache.put(high, "expired-high")
        cache.put(standard, "expired-standard")
        cache.put(neighbor, "valid-neighbor")
        cache.removeAll { it.first == high.first }

        assertNull(cache.getOrLoad(high) { null })
        assertNull(cache.peek(high))
        assertNull(cache.peek(standard))
        assertEquals("fresh", cache.getOrLoad(high) { "fresh" })
        assertEquals("valid-neighbor", cache.peek(neighbor))
    }

    @Test fun anUnidentifiedLoginCannotShareAnAnonymousResolution() {
        assertNotEquals(scope("first", null, null), scope(null, null, null))
        assertNotEquals(scope("first", null, null), scope("second", null, null))
    }
}
