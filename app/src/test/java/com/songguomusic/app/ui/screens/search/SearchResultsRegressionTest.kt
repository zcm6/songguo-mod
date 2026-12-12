package com.songguomusic.app.ui.screens.search

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.supportsAlbumCatalog
import com.songguomusic.app.data.model.supportsArtistCatalog
import com.songguomusic.app.data.model.supportsAlbumSearch
import com.songguomusic.app.data.model.supportsArtistSearch
import com.songguomusic.app.data.remote.AccountFavoriteSnapshot
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.bindQishuiDirectory
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.QISHUI_PUBLIC_PLAYLIST
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.parseQqSongSearchPage
import com.songguomusic.app.ui.screens.catalog.CatalogReturnTarget
import com.songguomusic.app.ui.screens.catalog.artistPickerReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchResultsRegressionTest {
    private fun song(fields: String): Song = requireNotNull(parseQqCatalogSong(
        Json.parseToJsonElement("""{"name":"同名曲",$fields}""").jsonObject))

    @Test fun retryKeepsExistingSongsAndUsesExactlyTheFailedOffset() = runBlocking {
        val firstSong = song(""""id":1""")
        var visible = CatalogPage(listOf(firstSong), nextOffset = 40)
        val offsets = mutableListOf<Int>()
        try {
            visible = visible.loadNextSongSearchPage { offset ->
                offsets += offset
                parseQqSongSearchPage(Json.parseToJsonElement("""{"code":0,"req":{"code":0,"data":{}}}""").jsonObject, offset, 20)
            }
            throw AssertionError("A missing song bucket must fail the continuation")
        } catch (_: CatalogLoadException) {
            assertEquals(listOf(firstSong), visible.items)
            assertEquals(40, visible.nextOffset)
        }
        visible = visible.loadNextSongSearchPage { offset ->
            offsets += offset
            val body = """{"code":0,"req":{"code":0,"data":{"body":{"song":{"list":[{"id":2,"name":"下一页"}]}},"meta":{"sum":41,"nextpage":0}}}}"""
            parseQqSongSearchPage(Json.parseToJsonElement(body).jsonObject, offset, 20)
        }
        assertEquals(listOf(40, 40), offsets)
        assertEquals(listOf("1", "2"), visible.items.map(Song::remoteId))
        assertNull(visible.nextOffset)
    }

    @Test fun filteredAndDuplicatePagesKeepTheirOwnAdvancingCursor() = runBlocking {
        val track = song(""""id":42,"mid":"M42"""")
        val first = appendSongSearchPage(emptyList(), CatalogPage(emptyList(), 20), 0)
        assertTrue(first.items.isEmpty())
        val second = first.loadNextSongSearchPage { offset ->
            assertEquals(20, offset)
            CatalogPage(listOf(track), 47)
        }
        val repeated = second.loadNextSongSearchPage { offset ->
            assertEquals(47, offset)
            CatalogPage(listOf(track), 67)
        }
        assertEquals(listOf(track), repeated.items)
        assertEquals(67, repeated.nextOffset)
        assertThrows(CatalogLoadException::class.java) {
            appendSongSearchPage(repeated.items, CatalogPage(emptyList(), 67), 67)
        }
        Unit
    }

    @Test fun qqMergesAnUnambiguousPairAndKeepsConflictRowsSeparatelyAddressable() {
        val numeric = song(""""id":42""")
        val mid = song(""""mid":"M42"""")
        val full = song(""""id":42,"mid":"M42"""")
        val conflicting = song(""""id":43,"mid":"M42"""")
        assertEquals(listOf(full), appendSongSearchPage(listOf(numeric, mid), CatalogPage(listOf(full)), 20).items)
        val separate = appendSongSearchPage(listOf(full), CatalogPage(listOf(conflicting, mid, numeric)), 20).items
        assertEquals(listOf(full, conflicting, mid), separate)
        assertEquals(3, separate.map(Song::platformRowKey).distinct().size)
    }

    @Test fun searchCategoriesExposePublicQqAndQishuiPlaylists() {
        for (source in MusicSource.entries) {
            val kinds = searchResultKinds(source)
            val supported = source == MusicSource.QQ || source == MusicSource.QISHUI || source == MusicSource.BODIAN
            assertEquals(supported, SearchResultKind.PLAYLISTS in kinds)
            assertEquals(if (supported) SearchResultKind.PLAYLISTS else SearchResultKind.SONGS,
                resolveSearchResultKind(source, SearchResultKind.PLAYLISTS))
            assertEquals(source.supportsArtistSearch, SearchResultKind.ARTISTS in kinds)
            assertEquals(source.supportsAlbumSearch, SearchResultKind.ALBUMS in kinds)
        }
        assertEquals(listOf("单曲", "歌手", "专辑", "歌单"), searchResultKinds(MusicSource.QISHUI).map { it.label(MusicSource.QISHUI) })
        assertEquals(listOf("歌曲", "歌手", "专辑", "歌单"), searchResultKinds(MusicSource.BODIAN).map { it.label(MusicSource.BODIAN) })
        assertEquals("歌单", SearchResultKind.PLAYLISTS.label(MusicSource.QQ))
        assertTrue(MusicSource.QISHUI.supportsArtistCatalog)
        assertTrue(MusicSource.QISHUI.supportsAlbumCatalog)
        assertTrue(MusicSource.BODIAN.supportsArtistCatalog)
        assertTrue(MusicSource.BODIAN.supportsAlbumCatalog)
    }

    @Test fun publicPlaylistPagesKeepPlatformOrderAndCursorAcrossDuplicateAndEmptyPages() = runBlocking {
        val key = CatalogSearchKey("民谣", MusicSource.QQ, SearchResultKind.PLAYLISTS)
        val first = PlatformPlaylist(key.source, "401", "同名歌单")
        val second = first.copy(id = "402")
        val offsets = mutableListOf<Int>()
        suspend fun read(existing: List<PlatformPlaylist>, offset: Int, response: CatalogPage<PlatformPlaylist>) =
            requireNotNull(loadPlaylistSearchPage(key, existing, offset, isCurrent = { true }) { source, text, cursor, limit ->
                assertEquals(key.source, source)
                assertEquals(key.query, text)
                assertEquals(20, limit)
                offsets += cursor
                response
            })

        val initial = read(emptyList(), 0, CatalogPage(listOf(first, first.copy(name = "另一次出现")), 23))
        assertEquals(listOf(first), initial.items)
        val repeated = read(initial.items, requireNotNull(initial.nextOffset), CatalogPage(listOf(first), 49))
        val filtered = read(repeated.items, requireNotNull(repeated.nextOffset), CatalogPage(emptyList(), 71))
        assertEquals(initial.items, filtered.items)
        val last = read(filtered.items, requireNotNull(filtered.nextOffset), CatalogPage(listOf(second, first)))
        assertEquals(listOf(first, second), last.items)
        assertNull(last.nextOffset)
        assertEquals(listOf(0, 23, 49, 71), offsets)

        val refreshed = read(last.items, 0, CatalogPage(emptyList()))
        assertTrue(refreshed.items.isEmpty())
        assertNull(refreshed.nextOffset)
        assertEquals("playlist:QQ:401", first.searchResultKey)
        assertEquals("playlist:QISHUI:401", first.copy(source = MusicSource.QISHUI).searchResultKey)
    }

    @Test fun failedPlaylistPagesRetainVisibleRowsAndRetryAtTheFailedOffset() {
        val key = CatalogSearchKey("夜晚", MusicSource.QISHUI, SearchResultKind.PLAYLISTS)
        val first = PlatformPlaylist(key.source, "101", "第一份歌单", writable = false,
            platformData = mapOf(QISHUI_PUBLIC_PLAYLIST to "true"))
        val next = first.copy(id = "109", name = "第二份歌单")
        var visible = CatalogPage(listOf(first), 38)
        val offsets = mutableListOf<Int>()
        fun readMore(fetch: () -> CatalogPage<PlatformPlaylist>) = runBlocking {
            val page = loadPlaylistSearchPage(key, visible.items, requireNotNull(visible.nextOffset), isCurrent = { true }) {
                _, _, offset, _ -> offsets += offset; fetch()
            }
            visible = requireNotNull(page)
        }
        assertThrows(CatalogLoadException::class.java) { readMore { throw CatalogLoadException("歌单暂时不可用") } }
        assertThrows(CatalogLoadException::class.java) { readMore { CatalogPage(listOf(next), 38) } }
        assertThrows(CatalogLoadException::class.java) { readMore { CatalogPage(listOf(next.copy(source = MusicSource.QQ))) } }
        assertThrows(CatalogLoadException::class.java) { readMore { CatalogPage(listOf(next.copy(id = ""))) } }
        assertThrows(CatalogLoadException::class.java) { readMore { CatalogPage(listOf(next.copy(platformData = emptyMap()))) } }
        assertThrows(CatalogLoadException::class.java) { readMore { CatalogPage(listOf(next.bindQishuiDirectory("private-generation", "101"))) } }
        assertEquals(listOf(first), visible.items)
        assertEquals(38, visible.nextOffset)
        readMore { CatalogPage(listOf(next)) }
        assertEquals(List(7) { 38 }, offsets)
        assertEquals(listOf(first, next), visible.items)
        assertNull(visible.nextOffset)
    }

    @Test fun playlistSearchDiscardsLatePagesWhenTheSourceOrQueryChanges() = runBlocking {
        val key = CatalogSearchKey("夜晚", MusicSource.QQ, SearchResultKind.PLAYLISTS)
        for (changed in listOf(key.copy(source = MusicSource.QISHUI), key.copy(query = "清晨"), key.copy(kind = SearchResultKind.SONGS))) {
            var current = key
            val started = CompletableDeferred<Unit>()
            val response = CompletableDeferred<CatalogPage<PlatformPlaylist>>()
            val pending = async {
                loadPlaylistSearchPage(key, emptyList(), 20, isCurrent = { current == key }) { _, _, _, _ ->
                    started.complete(Unit)
                    response.await()
                }
            }
            started.await()
            current = changed
            response.complete(CatalogPage(listOf(PlatformPlaylist(key.source, "401", "夜间歌单"))))
            assertNull(pending.await())
            assertFalse(retainSearchContent(key, current, onlineEnabled = true))
            assertNull(loadPlaylistSearchPage(key, emptyList(), 40, isCurrent = { current == key }) { _, _, _, _ ->
                throw AssertionError("An obsolete search must not launch another page")
            })
        }
    }

    @Test fun publicQishuiSearchPreservesTabAndListPositionAcrossAccountChanges() = runBlocking {
        fun scope(loggedIn: Set<MusicSource>) = resolveSearchSourceScope("builtin:QISHUI", MusicSource.QQ,
            resolveSearchSourceOptions(false, loggedIn), emptyList(), emptySet(), null)
        val signedOut = scope(emptySet())
        val signedIn = scope(setOf(MusicSource.QISHUI))
        val kind = SearchResultKind.PLAYLISTS
        val key = signedOut.key(" 夜晚 ", kind)
        val origin = SearchDetailReturn("home-entry", key, signedOut.browsingSelection, SearchListPosition(3, 7))
        assertNull(signedOut.unavailableMessage)
        assertEquals("夜晚", key.query)
        assertEquals(key, signedIn.key("夜晚", kind))
        assertTrue(origin.matches(origin.owner, signedIn.key("夜晚", kind), signedIn.browsingSelection))
        assertEquals(SearchListPosition(3, 7), origin.position)
        assertFalse(origin.matches(origin.owner, signedIn.key("晨光", kind), signedIn.browsingSelection))
        assertFalse(origin.matches(origin.owner, signedIn.key("夜晚", SearchResultKind.SONGS), signedIn.browsingSelection))
        assertFalse(origin.matches("other-entry", key, signedIn.browsingSelection))

        val publicRow = PlatformPlaylist(key.source, "401", "夜间歌单", writable = false,
            platformData = mapOf(QISHUI_PUBLIC_PLAYLIST to "true"))
        val privateRow = publicRow.copy(name = "个人目录").bindQishuiDirectory("generation", "101")
        val next = publicRow.copy(id = "402")
        val page = loadPlaylistSearchPage(key, listOf(privateRow, publicRow), 1, isCurrent = { true }) { _, _, _, _ ->
            CatalogPage(listOf(next))
        }
        assertEquals(listOf(publicRow, next), page?.items)
        assertFalse(key.acceptsPlaylist(privateRow))
    }

    @Test fun cancelledPublicPlaylistReadReleasesOnlyItsOwnLoadingState() = runBlocking {
        val key = CatalogSearchKey("夜晚", MusicSource.QISHUI, SearchResultKind.PLAYLISTS)
        val loading = MutableStateFlow(true)
        var activeGeneration = 1L
        var failure: Throwable? = null
        val reading = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                loadPlaylistSearchPage(key, emptyList(), 0, isCurrent = { true }) { _, _, _, _ -> awaitCancellation() }
            } catch (cancelled: CancellationException) {
                failure = cancelled
                throw cancelled
            } finally {
                loading.finishSearchLoading(1L, activeGeneration)
            }
        }
        activeGeneration = 2L
        reading.cancelAndJoin()
        assertTrue(failure is CancellationException)
        assertTrue(loading.value)
        loading.finishSearchLoading(2L, activeGeneration)
        assertFalse(loading.value)
    }

    @Test fun qishuiSearchRowMenuRequiresARealTrackOrCreditedIdentity() {
        val legacy = song(""""id":1""").copy(source = MusicSource.QISHUI, remoteId = "legacy", catalogArtists = emptyList(), catalogAlbum = null)
        assertFalse(legacy.canPlayFromSearch())
        assertFalse(legacy.hasSearchRowMenu(canAddToPlaylist = false))
        val artist = CatalogArtist(legacy.source, "123", "署名歌手")
        val album = CatalogAlbum(legacy.source, "456", "署名专辑")
        assertTrue(legacy.copy(catalogArtists = listOf(artist)).hasSearchRowMenu(false))
        assertTrue(legacy.copy(catalogAlbum = album).hasSearchRowMenu(false))
        assertFalse(legacy.copy(catalogAlbum = album.copy(source = MusicSource.QQ)).hasSearchRowMenu(false))
        val identified = legacy.copy(remoteId = "789")
        assertTrue(identified.canPlayFromSearch())
        assertTrue(identified.hasSearchRowMenu(false))
        for (badId in listOf(null, "", "000", "789&redirect=foreign", "song-library:liked-tracks")) {
            assertFalse(identified.copy(remoteId = badId).canPlayFromSearch())
        }
        assertTrue(identified.copy(platformData = mapOf("unplayable_reason" to "旧目录提示")).canPlayFromSearch())
    }

    @Test fun returningFromEachQishuiCategoryRestoresOnlyItsOwnQueryAndPosition() {
        val selection = "builtin:QISHUI"
        for (kind in listOf(SearchResultKind.ARTISTS, SearchResultKind.ALBUMS, SearchResultKind.PLAYLISTS)) {
            val key = CatalogSearchKey("目录关键词", MusicSource.QISHUI, kind)
            val origin = SearchDetailReturn("home-search", key, selection, SearchListPosition(9, 31))
            assertTrue(origin.matches("home-search", key, selection))
            assertFalse(origin.matches("home-search", key.copy(kind = SearchResultKind.SONGS), selection))
            assertFalse(origin.matches("home-search", key.copy(query = "另一个关键词"), selection))
            assertEquals(SearchListPosition(9, 31), origin.position)
        }
    }

    @Test fun songMenuSavesItsSearchPositionWhenTheAlbumOrChosenArtistPageOpens() {
        val key = CatalogSearchKey("多远都要在一起", MusicSource.QISHUI, SearchResultKind.SONGS)
        val origin = SearchDetailReturn("home-search", key, "builtin:QISHUI", SearchListPosition(18, 37))
        var saved: SearchDetailReturn? = null
        val menu = CatalogReturnTarget(anchor = { null },
            onPageOpened = origin.afterSongPageOpens(isCurrent = { true }) { saved = it })
        val picker = menu.artistPickerReturn()
        assertNull(saved)
        assertNull(picker.anchor)
        requireNotNull(picker.onPageOpened).invoke()
        assertEquals(origin, saved)

        saved = null
        requireNotNull(menu.onPageOpened).invoke()
        assertEquals(SearchListPosition(18, 37), saved?.position)
        assertEquals(key, saved?.key)
        assertEquals("home-search", saved?.owner)
    }

    @Test fun aStaleSongMenuCannotRestoreAnotherSearchAfterArtistResolution() {
        val key = CatalogSearchKey("歌曲", MusicSource.QQ, SearchResultKind.SONGS)
        val origin = SearchDetailReturn("standalone-search", key, "builtin:QQ", SearchListPosition(7, 12))
        var activeKey = key
        var saves = 0
        fun prepare() = origin.afterSongPageOpens(isCurrent = { activeKey == key }) { saves++ }
        val deferred = requireNotNull(prepare())
        assertEquals(0, saves)
        activeKey = key.copy(query = "另一首歌曲")
        deferred()
        assertEquals(0, saves)
        assertNull(prepare())
        val albumSearch = origin.copy(key = key.copy(kind = SearchResultKind.ALBUMS))
        assertNull(albumSearch.afterSongPageOpens(isCurrent = { true }) { saves++ })
    }

    @Test fun returningFromDetailsRequiresSameOwnerQueryCategoryAndBrowsingSource() {
        for (kind in listOf(SearchResultKind.SONGS, SearchResultKind.ARTISTS, SearchResultKind.PLAYLISTS)) {
            val key = CatalogSearchKey("关键词", MusicSource.QQ, kind)
            val owner = "home-entry"
            val selection = "builtin:QQ"
            val origin = SearchDetailReturn(owner, key, selection, SearchListPosition(index = 23, offset = 51))
            assertTrue(origin.matches(owner, key.copy(), selection))
            assertEquals(SearchListPosition(23, 51), origin.position)
            assertFalse(origin.matches("library-entry", key, selection))
            assertFalse(origin.matches(owner, key.copy(query = "新搜索"), selection))
            assertFalse(origin.matches(owner, key.copy(kind = SearchResultKind.ALBUMS), selection))
            assertFalse(origin.matches(owner, key.copy(source = MusicSource.QISHUI), selection))
            assertFalse(origin.matches(owner, key, "builtin:KUGOU"))
        }
    }

    @Test fun favoriteLooksUpUnknownBeforeChoosingTheMutationAndUsesKnownFalseDirectly() = runBlocking {
        var cloud = true
        var known: Boolean? = null
        val calls = mutableListOf<String>()
        suspend fun tap() = toggleConfirmedSearchFavorite(
            cached = { known }, refresh = { calls += "read"; cloud.also { known = it } }, stillCurrent = { true },
            toggle = { calls += "flip"; (!requireNotNull(known)).also { cloud = it; known = it } },
        )
        assertEquals(false, tap())
        assertFalse(cloud)
        assertEquals(true, tap())
        assertTrue(cloud)
        assertEquals(listOf("read", "flip", "flip"), calls)
    }

    @Test fun neteaseSearchUsesServiceIdAndDisplayedOwnerForReadsAndWrites() = runBlocking {
        val track = song(""""id":99""").copy(source = MusicSource.NETEASE, id = 99, remoteId = "42")
        val owner = "701"
        val confirmed = mutableMapOf((99L to owner) to false, (42L to "702") to false)
        val writes = mutableListOf<Triple<Long, Boolean, String>>()
        var refreshes = 0
        suspend fun tap() = toggleNeteaseSearchFavorite(track, owner,
            cached = { id, expected -> confirmed[id to expected] },
            refresh = { refreshes++; confirmed[42L to owner] = true }, stillCurrent = { true },
            setLiked = { id, liked, expected ->
                writes += Triple(id, liked, expected)
                confirmed[id to expected] = liked
                true
            })
        assertEquals(false, tap())
        assertEquals(true, tap())
        assertEquals(1, refreshes)
        assertEquals(listOf(Triple(42L, false, owner), Triple(42L, true, owner)), writes)
    }

    @Test fun neteaseSearchSkipsWritesAfterOwnerChangeUnknownReadOrInvalidServiceId() {
        val track = song(""""id":99""").copy(source = MusicSource.NETEASE, remoteId = "42")
        var currentOwner = "701"
        var reads = 0
        var writes = 0
        suspend fun tap(row: Song, nextOwner: String) = toggleNeteaseSearchFavorite(row, "701",
            cached = { _, _ -> null }, refresh = { reads++; currentOwner = nextOwner },
            stillCurrent = { currentOwner == "701" }, setLiked = { _, _, _ -> writes++; true })
        assertNull(runBlocking { tap(track, "702") })
        currentOwner = "701"
        assertThrows(IllegalStateException::class.java) { runBlocking { tap(track, currentOwner) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { tap(track.copy(remoteId = "invalid"), currentOwner) } }
        assertEquals(2, reads)
        assertEquals(0, writes)
    }

    @Test fun kugouAndPluginSearchRowsKeepUnknownAndBindEachDisplayedOwner() {
        val kugou = song(""""id":42""").copy(source = MusicSource.KUGOU)
        val unknown = kugou.copy(remoteId = "43")
        val pluginA = kugou.copy(source = MusicSource.PLUGIN, pluginId = "a")
        val pluginB = pluginA.copy(pluginId = "b")
        val owner = SearchFavoriteAccount(MusicSource.KUGOU, "701", null)
        val a = SearchFavoriteAccount(MusicSource.PLUGIN, "plugin:a:old", null)
        val b = SearchFavoriteAccount(MusicSource.PLUGIN, "plugin:b:current", null)
        val confirmed = AccountFavoriteSnapshot("701", FavoriteSnapshot(mapOf(kugou.stableKey to false)))
        fun rows(kugouOwner: SearchFavoriteAccount) = searchSongFavoriteRows(listOf(kugou, unknown, pluginA, pluginB),
            accountFor = { when (it.pluginId) { "a" -> a; "b" -> b; else -> kugouOwner } },
            lookup = { row, account -> if (row.source == MusicSource.KUGOU) confirmed.lookup(row, account.owner) else true.takeIf { account == a } })
        val displayed = rows(owner)
        assertEquals(mapOf(kugou.platformRowKey() to false), displayed.getValue(kugou.sourceIdentity).known)
        assertTrue(rows(owner.copy(owner = "702")).getValue(kugou.sourceIdentity).known.isEmpty())
        assertEquals(true, displayed.getValue(pluginA.sourceIdentity).known[pluginA.platformRowKey()])
        assertTrue(displayed.getValue(pluginB.sourceIdentity).known.isEmpty())
        val action = PluginSearchAction(pluginA, "a", "scope-a", requireNotNull(a.owner), 1L)
        assertTrue(action.belongsTo(displayed.getValue(pluginA.sourceIdentity).account))
        assertFalse(action.belongsTo(displayed.getValue(pluginB.sourceIdentity).account))
        assertFalse(action.belongsTo(a.copy(owner = "plugin:a:new")))
    }

    @Test fun failedOrCancelledFavoriteReadNeverWrites() {
        var writes = 0
        for (failure in listOf(IllegalStateException("读取失败"), CancellationException("搜索已关闭"))) {
            assertThrows(failure.javaClass) {
                runBlocking {
                    toggleConfirmedSearchFavorite(cached = { null }, refresh = { throw failure },
                        stillCurrent = { true }, toggle = { writes++; true })
                }
            }
        }
        assertEquals(0, writes)
    }

    @Test fun favoriteRechecksBothSearchAndAccountAfterReading() = runBlocking {
        val bound = SearchFavoriteAccount(MusicSource.QISHUI, null, "generation-a")
        for (switchAccount in listOf(false, true)) {
            var currentAccount = bound
            var currentQuery = "第一条搜索"
            var writes = 0
            val result = toggleConfirmedSearchFavorite(cached = { null }, refresh = {
                if (switchAccount) currentAccount = bound.copy(generation = "generation-b") else currentQuery = "第二条搜索"
                true
            }, stillCurrent = { currentQuery == "第一条搜索" && bound.stillMatches(currentAccount) }, toggle = { writes++; false })
            assertNull(result)
            assertEquals(0, writes)
        }
    }

    @Test fun qqRowsWithCachedAvailabilityStillAcceptExplicitSelection() {
        val qq = song("\"id\":42,\"mid\":\"M42\"")
        val restricted = qq.copy(platformData = qq.platformData + ("unplayable_reason" to "旧目录的权益提示"))
        assertTrue(qq.canPlayFromSearch())
        assertTrue(restricted.canPlayFromSearch())
        assertFalse(restricted.copy(source = MusicSource.NETEASE).canPlayFromSearch())
    }

    @Test fun favoriteSnapshotChecksTheCurrentOwnerBeforeReportingTrueOrFalse() {
        val qq = song(""""id":42,"mid":"M42"""")
        val other = song(""""id":43""")
        val known = AccountFavoriteSnapshot("72", FavoriteSnapshot(mapOf("QQ:42" to true), complete = true))
        assertEquals(true, known.lookup(qq, "72"))
        assertEquals(false, known.lookup(other, "72"))
        for (owner in listOf(null, "", "73")) {
            assertNull(known.lookup(qq, owner))
            assertNull(known.lookup(other, owner))
        }
        val qishui = qq.copy(source = MusicSource.QISHUI, remoteId = "42")
        val partial = AccountFavoriteSnapshot("72", FavoriteSnapshot(emptyMap()))
        assertNull(partial.lookup(qishui, "72"))
    }

    @Test fun qishuiCanLearnOwnerWithinOneGenerationAndQqRequiresItsRealOwner() {
        val qishui = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true, credentialGeneration = "generation-a")
        val before = requireNotNull(qishui.searchFavoriteAccount())
        val identified = requireNotNull(qishui.copy(userId = "owner-1").searchFavoriteAccount())
        assertTrue(before.stillMatches(identified))
        assertFalse(identified.stillMatches(identified.copy(owner = "owner-2")))
        assertFalse(before.stillMatches(identified.copy(generation = "generation-b")))
        assertNull(qishui.copy(loggedIn = false).searchFavoriteAccount())
        assertNull(qishui.copy(credentialGeneration = "").searchFavoriteAccount())
        val qq = PlatformSession(MusicSource.QQ, loggedIn = true, writeReady = true, userId = "72")
        val qqAccount = requireNotNull(qq.searchFavoriteAccount())
        assertEquals("72", qqAccount.owner)
        assertNull(qqAccount.generation)
        assertNull(qq.copy(userId = "").searchFavoriteAccount())
        assertNotNull(qq.copy(userId = "73").searchFavoriteAccount())
        assertFalse(qqAccount.stillMatches(qq.copy(userId = "73").searchFavoriteAccount()))
        val qqSignedIn = qq.copy(credentialGeneration = "generation-a")
        val displayed = requireNotNull(qqSignedIn.searchFavoriteAccount())
        assertEquals("generation-a", displayed.generation)
        assertTrue(displayed.stillMatches(qqSignedIn.searchFavoriteAccount()))
        assertFalse(displayed.stillMatches(qqSignedIn.copy(credentialGeneration = "generation-b").searchFavoriteAccount()))
    }
}
