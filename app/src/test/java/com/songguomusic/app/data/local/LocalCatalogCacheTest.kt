package com.songguomusic.app.data.local

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LocalCatalogCacheTest {
    @Test fun cacheRechecksVolumeGenerationExpiryAndPermission() = runBlocking {
        var now = 0L
        var volumes = mapOf("external_primary" to VolumeRevision("a", 5))
        var permitted = true
        var reads = 0
        val cache = LocalCatalogCache({ permitted }, { now }, { volumes }) { reads++; LocalAudioCatalog(emptyList()) }
        suspend fun visit() = cache.load(forceRefresh = false, checkMediaChanges = true)
        val original = visit()
        now = 59_999
        assertSame(original, visit())
        now = 60_000
        val expired = visit()
        assertNotSame(original, expired)
        volumes = mapOf("external_primary" to VolumeRevision("a", 6))
        val edited = visit()
        assertNotSame(expired, edited)
        volumes = volumes + ("1234-abcd" to VolumeRevision("b", 1))
        val mounted = visit()
        assertNotSame(edited, mounted)
        permitted = false
        assertNotSame(mounted, cache.load(false, false))
        assertEquals(5, reads)
    }

    @Test fun concurrentOlderProviderRefreshesShareOneScan() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val cache = LocalCatalogCache({ true }, { 0 }, { null }) {
            reads++
            entered.complete(Unit)
            release.await()
            LocalAudioCatalog(emptyList())
        }
        val first = async { cache.load(true, true) }
        entered.await()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { cache.load(true, true) }
        release.complete(Unit)
        val original = first.await()
        assertSame(original, waiting.await())
        assertSame(original, cache.load(false, false))
        assertEquals(1, reads)
        assertNotSame(original, cache.load(false, true))
        assertEquals(2, reads)
    }

    @Test fun failedRefreshCannotResurrectThePreviousCatalog() = runBlocking {
        val failure = IOException("存储卷已移除")
        var reads = 0
        val cache = LocalCatalogCache({ true }, { 0 }, { null }) {
            reads++
            if (reads == 2) throw failure
            LocalAudioCatalog(emptyList())
        }
        val original = cache.load(false, false)
        assertSame(failure, runCatching { cache.load(true, false) }.exceptionOrNull())
        assertNotSame(original, cache.load(false, false))
        assertEquals(3, reads)
    }

    @Test fun invalidationDuringFirstReadDiscardsTheInFlightSnapshot() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var reads = 0
        val cache = LocalCatalogCache({ true }, { 0 }, { null }) {
            reads++
            entered.complete(Unit)
            release.await()
            LocalAudioCatalog(emptyList())
        }
        val first = async { cache.load(false, false) }
        entered.await()
        cache.invalidate()
        release.complete(Unit)
        assertNull(first.await())
        val next = cache.load(false, false)
        assertSame(next, cache.load(false, false))
        assertEquals(2, reads)
    }
}
