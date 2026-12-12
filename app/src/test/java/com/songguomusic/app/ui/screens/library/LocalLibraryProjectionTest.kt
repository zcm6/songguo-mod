package com.songguomusic.app.ui.screens.library

import com.songguomusic.app.data.local.MEDIA_STORE_ALBUM_ARTIST
import com.songguomusic.app.data.local.MEDIA_STORE_ARTIST_ID
import com.songguomusic.app.data.local.mediaStoreSongProjection
import com.songguomusic.app.data.model.LibraryVisit
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.screens.mine.LocalMusicDirectory
import com.songguomusic.app.ui.screens.mine.PlaylistDestination
import com.songguomusic.app.ui.screens.mine.recentLibraryItems
import com.songguomusic.app.ui.screens.playlist.playlistVisibleSongs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLibraryProjectionTest {
    @Test fun olderAndroidQueriesKeepArtistIdsWithoutRequestingTheAlbumArtistColumn() {
        val androidEight = mediaStoreSongProjection(26).toList()
        assertTrue("artist_id" in androidEight)
        assertTrue("album_id" in androidEight)
        assertTrue("_display_name" in androidEight)
        assertTrue("_size" in androidEight)
        assertTrue("_data" in androidEight)
        assertFalse("relative_path" in androidEight)
        assertFalse("volume_name" in androidEight)
        assertFalse("album_artist" in androidEight)
        assertEquals(androidEight, mediaStoreSongProjection(28).toList())

        val androidTen = androidEight + listOf("volume_name", "relative_path")
        assertEquals(androidTen, mediaStoreSongProjection(29).toList())
        val androidEleven = androidTen + "album_artist"
        assertEquals(androidEleven, mediaStoreSongProjection(30).toList())
        assertEquals(androidEleven, mediaStoreSongProjection(37).toList())
    }

    @Test fun albumsUseMediaStoreIdentityAndReturnOnlyTheirOriginalOrderedTracks() {
        val opening = song(80, "Z", albumId = 7, track = 1)
        val later = song(25, "A", albumId = 7, track = 2)
        val tied = song(15, "A", albumId = 7, track = 2)
        val otherEdition = song(22, "Elsewhere", albumId = 8)
        val foreign = opening.copy(source = MusicSource.NETEASE)
        val songs = listOf(foreign, later, otherEdition, tied, opening, later)
        val albums = localCatalogAlbums(songs)

        assertEquals(listOf("7", "8"), albums.map { it.id })
        assertTrue(albums.all { it.source == MusicSource.LOCAL && it.name == "Release" })
        assertEquals(listOf(3, 1), albums.map { it.songCount })
        assertEquals("content://media/external/audio/albumart/7", albums.first().artworkUrl)
        assertEquals(listOf(opening, tied, later), localCatalogAlbumSongs(songs, albums.first().id))
        assertEquals(listOf(otherEdition), localCatalogAlbumSongs(songs, albums.last().id))
        assertEquals(albums, localCatalogAlbums(songs.reversed()))
        assertTrue(localCatalogAlbumSongs(songs, "missing").isEmpty())
    }

    @Test fun artistsKeepSeparateIdsAndCountTheAlbumsInTheirOwnTracks() {
        val first = song(31, "B", albumId = 5, artistId = 3)
        val second = song(23, "A", albumId = 9, artistId = 3)
        val third = song(12, "A", albumId = 5, artistId = 3)
        val homonym = song(43, "Z", albumId = 9, artistId = 4)
        val singles = song(7, "First", albumId = 0, artist = "Another", artistId = 6)
        val foreign = second.copy(id = 90, source = MusicSource.QQ)
        val songs = listOf(first, second, homonym, third, second, singles, foreign)
        val artists = localCatalogArtists(songs)

        assertEquals(listOf("6", "3", "4"), artists.map { it.id })
        assertTrue(artists.all { it.source == MusicSource.LOCAL })
        assertEquals(listOf(1, 3, 1), artists.map { it.songCount })
        assertEquals(listOf(1, 2, 1), artists.map { it.albumCount })
        val main = artists[1]
        assertEquals("content://media/external/audio/albumart/5", main.artworkUrl)
        assertEquals(listOf(third, second, first), localCatalogArtistSongs(songs, main.id))
        assertEquals(listOf(homonym), localCatalogArtistSongs(songs, artists.last().id))
        assertEquals(artists, localCatalogArtists(songs.reversed()))
        assertTrue(localCatalogArtistSongs(songs, "missing").isEmpty())
    }

    @Test fun albumsWithoutIdsUseBothTagsAndHonorTheAlbumArtistAcrossGuests() {
        val guest = song(33, "Guest", album = "A:B", artist = "Soloist", albumArtist = "Group")
        val older = song(34, "Duo", album = " a:b ", artist = " group ")
        val differentTitle = song(35, "Live", album = "A", artist = "B:Group")
        val differentCredit = song(36, "Demo", album = "A:B", artist = "Band")
        val songs = listOf(guest, differentTitle, differentCredit, older)
        val albums = localCatalogAlbums(songs)

        assertEquals(3, albums.size)
        val shared = albums.single { it.songCount == 2 }
        assertEquals("Group", shared.artistName)
        assertNull(shared.artworkUrl)
        assertEquals(listOf(older, guest), localCatalogAlbumSongs(songs, shared.id))
        assertEquals(albums, localCatalogAlbums(songs.reversed()))
        assertEquals(3, albums.map { it.id }.toSet().size)
    }

    @Test fun oldTagsAndUnknownSentinelsGetStableFallbacksWithoutArtworkForAlbumZero() {
        val blank = song(21, "B", artist = "  ", album = " <UNKNOWN> ", artistId = 0)
        val sentinel = song(22, "A", artist = " <unknown> ", album = "\t", albumId = -1, artistId = -1)
        val songs = listOf(blank, sentinel)
        val artist = localCatalogArtists(songs).single()
        val album = localCatalogAlbums(songs).single()

        assertEquals(Song.UNKNOWN_ALBUM, album.name)
        assertEquals(Song.UNKNOWN_ARTIST, album.artistName)
        assertEquals(Song.UNKNOWN_ARTIST, artist.name)
        assertEquals(2, album.songCount)
        assertEquals(2, artist.songCount)
        assertEquals(1, artist.albumCount)
        assertNull(album.artworkUrl)
        assertNull(artist.artworkUrl)
        assertEquals(listOf(sentinel, blank), localCatalogAlbumSongs(songs, album.id))
        assertEquals(listOf(sentinel, blank), localCatalogArtistSongs(songs, artist.id))
    }

    @Test fun artistNameFallbackGroupsCaseAndSpacingWithoutBorrowingANumericIdentity() {
        val upper = song(21, "B", artist = " Artist ")
        val lower = song(22, "A", artist = "artist")
        val identified = song(23, "C", artist = "Artist", artistId = 12)
        val songs = listOf(lower, identified, upper)
        val fallback = localCatalogArtists(songs).single { it.id != "12" }

        assertEquals(2, fallback.songCount)
        assertEquals(listOf(lower, upper), localCatalogArtistSongs(songs, fallback.id))
        assertEquals(listOf(identified), localCatalogArtistSongs(songs, "12"))
    }

    @Test fun devicePageKeepsTheMediaStoreOrderOfDistinctLocalSongs() {
        val lastAlphabetically = song(32, "Z")
        val firstAlphabetically = song(9, "A")
        val middle = song(19, "M")
        val songs = listOf(
            lastAlphabetically.copy(source = MusicSource.NETEASE), lastAlphabetically,
            firstAlphabetically, lastAlphabetically.copy(title = "Duplicate"), middle,
        )

        val page = localLibraryContent(songs, null)

        assertEquals(listOf(lastAlphabetically, firstAlphabetically, middle), page.songs)
        assertNull(page.album)
        assertNull(page.artist)
    }

    @Test fun albumAndArtistPagesResolveSameNamedEntriesByTheirLocalKeys() {
        val first = song(1, "Third", albumId = 7, artistId = 7, track = 2)
        val second = song(2, "After", albumId = 7, artistId = 8, track = 1)
        val third = song(3, "First", albumId = 8, artistId = 7, track = 1)
        val fourth = song(4, "Before", albumId = 8, artistId = 8, track = 2)
        val songs = listOf(first, fourth, second, third)
        val albums = localCatalogAlbums(songs)
        val artists = localCatalogArtists(songs)
        assertEquals(listOf("Release", "Release"), albums.map { it.name })
        assertEquals(listOf("Artist", "Artist"), artists.map { it.name })

        val albumTracks = mapOf("7" to listOf(second, first), "8" to listOf(third, fourth))
        for (album in albums) {
            val page = localLibraryContent(songs, album.stableKey)
            assertEquals(albumTracks.getValue(album.id), page.songs)
            assertEquals(album, page.album)
            assertNull(page.artist)
        }
        val artistTracks = mapOf("7" to listOf(third, first), "8" to listOf(second, fourth))
        for (artist in artists) {
            val page = localLibraryContent(songs, artist.stableKey)
            assertEquals(artistTracks.getValue(artist.id), page.songs)
            assertEquals(artist, page.artist)
            assertNull(page.album)
        }
    }

    @Test fun tagBasedDetailKeysPreserveSlashesSpacesAndColons() {
        val tagged = song(1, "First", album = "组曲/上: 夏日", artist = "A/B: 特别版")
        val other = song(2, "Second", album = "组曲", artist = "A")
        val songs = listOf(other, tagged)
        val album = localCatalogAlbums(songs).single { it.name == tagged.album }
        val artist = localCatalogArtists(songs).single { it.name == tagged.artist }

        assertEquals(LocalLibraryContent(listOf(tagged), album = album), localLibraryContent(songs, album.stableKey))
        assertEquals(LocalLibraryContent(listOf(tagged), artist = artist), localLibraryContent(songs, artist.stableKey))
    }

    @Test fun staleOrUnrelatedCatalogKeysReturnNoSongsOrVisitMetadata() {
        val deleted = song(1, "Deleted", albumId = 2, artistId = 3)
        val current = song(4, "Current", albumId = 3, artistId = 2)
        val deletedAlbum = localCatalogAlbums(listOf(deleted)).single()
        val deletedArtist = localCatalogArtists(listOf(deleted)).single()
        val liveAlbum = localCatalogAlbums(listOf(current)).single()
        val liveArtist = localCatalogArtists(listOf(current)).single()
        val keys = listOf(
            deletedAlbum.stableKey, deletedArtist.stableKey,
            liveAlbum.copy(source = MusicSource.NETEASE).stableKey,
            liveArtist.copy(source = MusicSource.QQ).stableKey, "",
        )

        for (key in keys) {
            assertEquals(key, LocalLibraryContent(emptyList()), localLibraryContent(listOf(current), key))
        }
    }

    @Test fun searchRowsUseOriginalIndicesWithinEachLocalPage() {
        val outside = song(10, "Guest Signal", albumId = 3, artistId = 3)
        val target = song(11, "Signal", albumId = 7, artistId = 8, track = 2)
        val albumOpener = song(12, "Interlude", albumId = 7, artistId = 9, track = 1)
        val artistFirst = song(13, "A", albumId = 6, artistId = 8)
        val artistSecond = song(14, "B", albumId = 6, artistId = 8)
        val songs = listOf(outside, artistFirst, artistSecond, albumOpener, target)
        val album = localCatalogAlbums(songs).single { it.id == "7" }
        val artist = localCatalogArtists(songs).single { it.id == "8" }
        val pages = listOf(
            localLibraryContent(songs, null) to listOf(0 to outside, 4 to target),
            localLibraryContent(songs, album.stableKey) to listOf(1 to target),
            localLibraryContent(songs, artist.stableKey) to listOf(2 to target),
        )

        for ((page, expected) in pages) {
            val matches = playlistVisibleSongs(page.songs, " SIGNAL ")
            assertEquals(expected, matches)
            for ((index, rowSong) in matches) assertEquals(rowSong, page.songs[index])
            assertEquals(page.songs.mapIndexed { index, song -> index to song }, playlistVisibleSongs(page.songs, ""))
            assertTrue(playlistVisibleSongs(page.songs, "absent").isEmpty())
        }
    }

    @Test fun mixedMultiValueCreditsKeepOneOriginalSongPerParticipant() {
        val raw = "林俊杰/孙燕姿、AC/DC; Daft Punk\u0000林俊杰＆王菲\u001fDaft Punk（Feat. Jay-Z）\n" +
            "陈奕迅 ft. 王菲；R&B / A-Lin & 五月天"
        val track = song(48, "合唱", albumId = 12, artist = raw, artistId = 900)
        val songs = listOf(track.copy(source = MusicSource.QQ), track, track.copy(title = "重复行"))
        val expected = setOf("林俊杰", "孙燕姿", "AC/DC", "Daft Punk", "王菲", "Jay-Z", "陈奕迅", "R&B", "A-Lin", "五月天")
        val artists = localCatalogArtists(songs)

        assertEquals(expected, artists.map { it.name }.toSet())
        assertEquals(expected.size, artists.size)
        assertSame(track, localLibraryContent(songs, null).songs.single())
        for (artist in artists) {
            assertEquals("tag:${artist.name.lowercase()}", artist.id)
            assertEquals(1, artist.songCount)
            assertEquals(1, artist.albumCount)
            assertEquals("content://media/external/audio/albumart/12", artist.artworkUrl)
            val page = localLibraryContent(songs, artist.stableKey)
            assertEquals(artist, page.artist)
            assertSame(track, page.songs.single())
            assertEquals(raw, page.songs.single().displayArtist)
        }
    }

    @Test fun soloIdsAndAliasesCollectSharedTracksOnceInPageOrder() {
        val solo = song(90, "Z", albumId = 8, artist = "Alice", artistId = 7)
        val alias = song(20, "B", albumId = 8, artist = "Ally", artistId = 7)
        val duet = song(8, "A", albumId = 3, artist = "ALICE featuring Ally / Bob", artistId = 77, track = 1)
        val live = song(4, "A", albumId = 3, artist = "Bob、alice", artistId = 78, track = 2)
        val otherSolo = song(60, "C", albumId = 9, artist = "Bob")
        val songs = listOf(duet, solo, live, otherSolo, alias, duet)
        val artists = localCatalogArtists(songs)
        val alice = artists.single { it.id == "7" }
        val bob = artists.single { it.id == "tag:bob" }

        assertEquals(listOf("Alice", "Bob"), artists.map { it.name })
        assertEquals(artists, localCatalogArtists(songs.reversed()))
        assertEquals(listOf(4, 3), artists.map { it.songCount })
        assertEquals(listOf(2, 2), artists.map { it.albumCount })
        assertTrue(artists.all { it.artworkUrl == "content://media/external/audio/albumart/3" })
        val alicePage = localLibraryContent(songs, alice.stableKey)
        assertEquals(LocalLibraryContent(listOf(live, duet, alias, solo), artist = alice), alicePage)
        assertEquals(listOf(1 to duet), playlistVisibleSongs(alicePage.songs, "featuring"))
        assertEquals(listOf(live, duet, otherSolo), localCatalogArtistSongs(songs, bob.id))
        assertEquals(listOf(duet, live), localCatalogAlbumSongs(songs, "3"))
        assertEquals(listOf(duet, solo, live, otherSolo, alias), localLibraryContent(songs, null).songs)
    }

    @Test fun homonymousSoloIdsLeaveUnattributedDuetsOnTheNameTag() {
        val first = song(1, "独唱一", artist = "林青", artistId = 31)
        val second = song(2, "独唱二", artist = " 林青 ", artistId = 32)
        val unnumbered = song(3, "B", artist = "林青")
        val duet = song(4, "A", artist = "林青&阿乐", artistId = 33)
        val songs = listOf(duet, second, unnumbered, first)
        val artists = localCatalogArtists(songs)

        assertEquals(setOf("31", "32", "tag:林青", "tag:阿乐"), artists.map { it.id }.toSet())
        assertEquals(artists, localCatalogArtists(songs.reversed()))
        assertEquals(listOf(first), localCatalogArtistSongs(songs, "31"))
        assertEquals(listOf(second), localCatalogArtistSongs(songs, "32"))
        assertEquals(listOf(duet, unnumbered), localCatalogArtistSongs(songs, "tag:林青"))
        assertEquals(listOf(duet), localCatalogArtistSongs(songs, "tag:阿乐"))
        assertTrue(localCatalogArtistSongs(songs, "33").isEmpty())
    }

    @Test fun repeatedOrUnknownCreditsNeverLendTheirJointIdToTheRemainingName() {
        val repeated = song(1, "A", artist = "Mika；MIKA; Mika", artistId = 17)
        val partial = song(2, "B", artist = "<unknown>\u0000Mika", artistId = 18)
        val songs = listOf(partial, repeated, repeated)
        val artist = localCatalogArtists(songs).single()

        assertEquals("tag:mika", artist.id)
        assertEquals("Mika", artist.name)
        assertEquals(2, artist.songCount)
        assertEquals(listOf(repeated, partial), localCatalogArtistSongs(songs, artist.id))
    }

    @Test fun compactConnectorsRequireEvidenceWhenTheyCouldBelongToAName() {
        val left = song(1, "独唱", artist = "张三", artistId = 51)
        val right = song(2, "独唱", artist = "李四", artistId = 52)
        val confirmed = song(3, "合唱", artist = "张三-李四", artistId = 53)
        val compact = song(4, "另一首", artist = "张三　／　王五＋赵六, 李四", artistId = 54)
        val band = song(5, "团体", artist = "海岸-乐团", artistId = 55)
        val foreign = song(6, "在线", artist = "乐团").copy(source = MusicSource.NETEASE)
        val coast = song(7, "独唱", artist = "海岸")
        val songs = listOf(confirmed, compact, band, foreign, left, right, coast)
        val artists = localCatalogArtists(songs)

        assertEquals(setOf("51", "52", "55", "tag:王五", "tag:赵六", "tag:海岸"), artists.map { it.id }.toSet())
        assertEquals("海岸-乐团", artists.single { it.id == "55" }.name)
        assertEquals(listOf(compact, confirmed, left), localCatalogArtistSongs(songs, "51"))
        assertEquals(listOf(compact, confirmed, right), localCatalogArtistSongs(songs, "52"))
    }

    @Test fun compactCreditsWithThreeKnownParticipantsKeepTheOriginalTrackInEachGroup() {
        val alice = song(1, "Solo", artist = "Alice", artistId = 11)
        val bob = song(2, "Solo", artist = "Bob", artistId = 12)
        val carol = song(3, "Solo", artist = "Carol", artistId = 13)
        val band = song(4, "Solo", artist = "AC/DC", artistId = 14)
        val trio = song(5, "Trio", artist = "Alice/Bob/Carol", artistId = 71)
        val withBand = song(6, "Encore", artist = "AC/DC,Alice,Carol", artistId = 72)
        val songs = listOf(alice, bob, carol, band, trio, withBand)

        assertEquals(setOf("Alice", "Bob", "Carol", "AC/DC"), localCatalogArtists(songs).map { it.name }.toSet())
        assertEquals(listOf(withBand, alice, trio), localCatalogArtistSongs(songs, "11"))
        assertEquals(listOf(bob, trio), localCatalogArtistSongs(songs, "12"))
        assertEquals(listOf(withBand, carol, trio), localCatalogArtistSongs(songs, "13"))
        assertEquals(listOf(withBand, band), localCatalogArtistSongs(songs, "14"))
    }

    @Test fun explicitTagValuesPreserveBandPunctuationAcrossSoloAndGuestCredits() {
        val name = "Earth, Wind & Fire"
        val tagged = song(1, "B", artist = "$name\u0000&TEAM", artistId = 70)
        val featured = song(2, "C", artist = "Guest & $name & Friend", artistId = 71)
        val solo = song(3, "A", artist = name, artistId = 72)
        val guest = song(4, "D", artist = "Guest feat. &TEAM", artistId = 73)
        val songs = listOf(featured, guest, solo, tagged)
        val artists = localCatalogArtists(songs)

        assertEquals(setOf(name, "&TEAM", "Guest", "Friend"), artists.map { it.name }.toSet())
        assertEquals(artists, localCatalogArtists(songs.reversed()))
        assertEquals(name, artists.single { it.id == "72" }.name)
        assertEquals(listOf(solo, tagged, featured), localCatalogArtistSongs(songs, "72"))
        assertEquals(listOf(tagged, guest), localCatalogArtistSongs(songs, "tag:&team"))
        assertEquals(listOf(featured, guest), localCatalogArtistSongs(songs, "tag:guest"))
    }

    @Test fun recentVisitsKeepPunctuatedParticipantKeysAndDropObsoleteJointKeys() {
        val name = "A/B: 特别版"
        val solo = song(1, "B", artist = name)
        val duet = song(2, "A", albumId = 7, artist = "$name / 来客", artistId = 94)
        val songs = listOf(solo, duet)
        val local = MusicSource.LOCAL
        val liveKey = "artist:LOCAL:tag:a/b: 特别版"
        val current = localLibraryContent(songs, liveKey)
        val artist = requireNotNull(current.artist)
        val oldArtists = listOf("94", "tag:${duet.artist.lowercase()}").map { artist.copy(id = it, name = duet.artist) }

        assertEquals(name, artist.name)
        assertEquals(listOf(duet, solo), current.songs)
        for (old in oldArtists) assertEquals(LocalLibraryContent(emptyList()), localLibraryContent(songs, old.stableKey))
        val visits = oldArtists.map { LibraryVisit(it.stableKey, local, "local", 2, artist = it) } +
            LibraryVisit(liveKey, local, "local", 1, artist = artist.copy(songCount = 1))
        val recent = recentLibraryItems(visits, emptyList(), mapOf(local to "local"), LocalMusicDirectory(songs)).single()
        assertEquals(liveKey, recent.stableKey)
        assertEquals(2, recent.songCount)
        assertEquals(artist, (recent.destination as PlaylistDestination.Artist).artist)
    }

    private fun song(
        id: Long,
        title: String,
        albumId: Long = 0,
        album: String = "Release",
        artist: String = "Artist",
        artistId: Long? = null,
        albumArtist: String? = null,
        track: Int = 0,
    ) = Song(
        id = id, title = title, artist = artist, album = album, albumId = albumId,
        durationMs = 90_000, path = null, dateAddedSec = 0, track = track,
        platformData = buildMap {
            if (artistId != null) put(MEDIA_STORE_ARTIST_ID, artistId.toString())
            if (albumArtist != null) put(MEDIA_STORE_ALBUM_ARTIST, albumArtist)
        },
    )
}
