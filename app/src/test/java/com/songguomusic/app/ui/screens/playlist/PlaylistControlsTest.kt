package com.songguomusic.app.ui.screens.playlist

import androidx.compose.runtime.mutableFloatStateOf
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import org.junit.Assert.*
import org.junit.Test

class PlaylistControlsTest {
    private val song = Song(id = 42, title = "Track", artist = "Artist", album = "Album", albumId = 1,
        durationMs = 120000, path = null, dateAddedSec = 0, track = 1,
        source = MusicSource.NETEASE, remoteId = "42")

    @Test fun playingRequiresOriginAndRealPlaybackButExactRowCanBeLocatedElsewhere() {
        val rows = listOf(song.copy(remoteId = "9"), song, song)
        assertEquals(1, playlistCurrentRow(rows, song, -1))
        assertEquals(2, playlistCurrentRow(rows, song.copy(title = "Refreshed"), 2))
        assertEquals(1, playlistCurrentRow(rows, song, 0))
        assertEquals(-1, playlistCurrentRow(rows, song.copy(source = MusicSource.QISHUI), 1))
        assertEquals(-1, playlistCurrentRow(rows, null, 1))
        assertTrue(playlistIsPlaying("NETEASE:1", "NETEASE:1", true, 2))
        assertFalse(playlistIsPlaying("NETEASE:1", "NETEASE:2", true, 1))
        assertFalse(playlistIsPlaying("NETEASE:1", "NETEASE:1", false, 1))
        assertFalse(playlistIsPlaying("NETEASE:1", "NETEASE:1", true, -1))
    }

    @Test fun conflictingQqIdentifiersNeverLocateTheWrongRow() {
        val row = song.copy(source = MusicSource.QQ, remoteId = "003TrackA", platformData = mapOf("songid" to "42"))
        val conflicting = row.copy(platformData = mapOf("songid" to "12"))
        assertEquals(-1, playlistCurrentRow(listOf(conflicting), row, 0))
        assertEquals(1, playlistCurrentRow(listOf(conflicting, row), row, 0))
    }

    @Test fun searchCanReverseOrResizeWithoutLosingTheBrowseOffset() {
        val lift = mutableFloatStateOf(0f)
        val state = PlaylistHeaderCollapseState().apply {
            configure(210f, 65f)
            setOffset(45f)
            searchLift = lift
        }
        lift.floatValue = .5f
        assertEquals(160f, state.offsetPx, .001f)
        lift.floatValue = 1.04f
        assertEquals(275f, state.offsetPx, .001f)
        assertEquals(0f, state.consume(100f), .001f)
        state.configure(210f, 75f, keepTitleCollapsed = true)
        assertEquals(285f, state.offsetPx, .001f)
        lift.floatValue = 0f
        assertEquals(45f, state.offsetPx, .001f)
    }

    @Test fun locatorGrowsLeftWithFixedSelectionCenterAndRejoinsBatchCapsule() {
        fun frame(loc: Float, batch: Float = 0f) =
            playlistBatchGlassShape(batch, 340f, 52f, 48f, 2f, 144f, 1f, loc)
        val circle = frame(0f)
        val capsule = frame(1f)
        assertEquals(circle.body.right, capsule.body.right, 0f)
        assertEquals(circle.body.left - 48f, capsule.body.left, 0f)
        assertEquals(circle.sourceCenter, capsule.sourceCenter)
        assertEquals(frame(0f, 1f).body, frame(1f, 1f).body)
    }
}
