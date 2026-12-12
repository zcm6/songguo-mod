package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class QqPlaybackBadgeObservationsTest {
    private val session = PlatformSession(MusicSource.QQ, true, true, userId = "42", credentialGeneration = "first")
    private val row = Song(7, "同名歌曲", "歌手", "专辑", 3, 240_000, null, 0, 2, MusicSource.QQ, remoteId = "7")
    private val detailed = row.copy(remoteId = "SongMid7", platformData = mapOf("songid" to "7", "pay_play" to "1"))
    private val denial = RemoteMusicRepository.PlaybackResolution(null, observedSong = detailed, vipRequired = true)
    private val evidence = QqPlaybackBadgeObservations()

    @Test fun openPlaylistReceivesTheBadgeAndReloginRemovesItsDisplayOverride() = runBlocking {
        val accounts = MutableStateFlow<PlatformSession?>(session)
        val original = listOf(row, row.copy(source = MusicSource.KUGOU), row)
        val shown = Channel<List<Song>>(Channel.UNLIMITED)
        val collecting = launch { evidence.applyTo(flowOf(original), accounts).collect { shown.send(it) } }
        try {
            withTimeout(3_000L) {
                assertSame(original, shown.receive())
                evidence.record("42", "first", row, denial)
                val marked = row.copy(platformData = mapOf("pay_play" to "1"))
                assertEquals(listOf(marked, original[1], marked), shown.receive())
                accounts.value = session.copy(credentialGeneration = "second")
                assertSame(original, shown.receive())
                accounts.value = session.copy(userId = "43")
                evidence.record("42", "first", row, denial)
                assertSame(original, evidence.applyTo(flowOf(original), accounts).first())
            }
        } finally {
            collecting.cancel()
        }
    }

    @Test fun visibleRowsGetMissingPricesBeforeSelectionAndReuseTheCatalogRead() = runBlocking {
        var reads = 0
        val checked = row.copy(platformData = mapOf("pay_play" to "0"))
        val load: suspend (Song) -> Song = { reads++; detailed }
        for (candidate in listOf(row, row, checked, row.copy(source = MusicSource.KUGOU))) {
            evidence.readMissingPrice("42", "first", candidate, load) { true }
        }
        val displayed = evidence.applyTo(flowOf(listOf(row, checked, row)), flowOf(session)).first()
        assertEquals(1, reads)
        assertEquals(listOf("1", "0", "1"), displayed.map { it.platformData["pay_play"] })
        assertSame(checked, displayed[1])
        assertEquals(row.copy(platformData = mapOf("pay_play" to "1")), displayed[0])
    }

    @Test fun oldLoginsWithNoGenerationCanReadAndDisplayMissingPrices() = runBlocking {
        val oldLogin = session.copy(credentialGeneration = "")
        assertEquals(null, oldLogin.credentialGenerationOrNull)
        evidence.readMissingPrice(oldLogin.userId, oldLogin.credentialGenerationOrNull, row, { detailed }) { true }
        val rows = flowOf(listOf(row))
        assertEquals("1", evidence.applyTo(rows, flowOf(oldLogin)).first().single().platformData["pay_play"])
        assertSame(row, evidence.applyTo(rows, flowOf(session)).first().single())
    }

    @Test fun lateCatalogReadsAfterReloginOrPlaybackCannotReplaceNewerEvidence() = runBlocking {
        val free = detailed.copy(platformData = detailed.platformData + ("pay_play" to "0"))
        val rows = flowOf(listOf(row))
        evidence.readMissingPrice("42", "first", row, { free }) { false }
        assertSame(row, evidence.applyTo(rows, flowOf(session)).first().single())
        evidence.record("42", "first", row, denial)
        evidence.readMissingPrice("42", "first", row, { free }) { true }
        assertEquals("1", evidence.applyTo(rows, flowOf(session)).first().single().platformData["pay_play"])
        val nextLogin = session.copy(credentialGeneration = "next")
        evidence.readMissingPrice("42", "next", row, { free }) { true }
        assertEquals("0", evidence.applyTo(rows, flowOf(nextLogin)).first().single().platformData["pay_play"])
    }

    @Test fun unavailableOrConflictingCatalogDetailKeepsTheVisibleRowUsable() = runBlocking {
        val rows = flowOf(listOf(row))
        evidence.readMissingPrice("42", "first", row, { throw java.io.IOException("offline") }) { true }
        evidence.readMissingPrice("42", "first", row, { detailed.copy(platformData = mapOf("songid" to "8", "pay_play" to "1")) }) { true }
        assertSame(row, evidence.applyTo(rows, flowOf(session)).first().single())
        evidence.readMissingPrice("42", "first", row, { detailed }) { true }
        assertEquals("1", evidence.applyTo(rows, flowOf(session)).first().single().platformData["pay_play"])
    }

    @Test fun ambiguousMidDoesNotMarkAnotherRecordingOrItsShortRow() = runBlocking {
        evidence.record("42", "first", row, denial)
        val short = detailed.copy(platformData = emptyMap())
        val conflict = short.copy(platformData = mapOf("songid" to "8"))
        val correct = short.copy(platformData = mapOf("songid" to "7"))
        val displayed = evidence.applyTo(flowOf(listOf(short, conflict, correct, row)), flowOf(session)).first()
        assertSame(short, displayed[0])
        assertSame(conflict, displayed[1])
        assertEquals("1", displayed[2].platformData["pay_play"])
        assertEquals("1", displayed[3].platformData["pay_play"])
    }

    @Test fun onlyThePriceFieldReturnsFromAnIdentifiedResult() = runBlocking {
        val subscriptionTrack = detailed.copy(remoteStreamUrl = "https://example.invalid/preview", isTrial = true,
            remoteHeaders = mapOf("fixture" to "transport"))
        evidence.record("42", "first", row, RemoteMusicRepository.PlaybackResolution(subscriptionTrack))
        val rows = flowOf(listOf(row))
        suspend fun displayed() = evidence.applyTo(rows, flowOf(session)).first().single()
        assertEquals(row.copy(platformData = mapOf("pay_play" to "1")), displayed())
        val free = detailed.copy(platformData = detailed.platformData + ("pay_play" to "0"))
        evidence.record("42", "first", row, RemoteMusicRepository.PlaybackResolution(null, observedSong = free))
        assertEquals(row.copy(platformData = mapOf("pay_play" to "0")), displayed())
    }

    @Test fun aMissingReasonUnrelatedRecordingOrOtherSourceCannotPublishABadge() = runBlocking {
        evidence.record("42", "first", row, RemoteMusicRepository.PlaybackResolution(null, "连接失败"))
        evidence.record("42", "first", row, denial.copy(observedSong = detailed.copy(platformData = mapOf("songid" to "8", "pay_play" to "1"))))
        evidence.record("42", "first", row, denial.copy(observedSong = detailed.copy(source = MusicSource.NETEASE)))
        val original = listOf(row)
        assertSame(original, evidence.applyTo(flowOf(original), flowOf(session)).first())
    }
}
