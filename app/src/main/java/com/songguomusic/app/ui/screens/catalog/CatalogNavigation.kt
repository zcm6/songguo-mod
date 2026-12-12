package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.ui.theme.SongText as Text

import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import com.songguomusic.app.ui.components.LocalGlassMenuReturnTarget
import com.songguomusic.app.ui.components.LocalGlassMenuRetainsChildren
import com.songguomusic.app.ui.components.LocalExternalGlassPanelHandoff
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SurfaceHandoff
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.trackSurfaceSource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.data.remote.catalog.knownCatalogReferences
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.ui.components.GlassDialogPageHandoff
import com.songguomusic.app.ui.components.GlassPanelInputHandoff
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.components.rememberGlassDialogPageHandoff
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.screens.player.SelectedSongCommentsSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Opaque request-scoped handle; current geometry and pixels remain owned by the initiating control. */
class CatalogReturnTarget internal constructor(
    internal val anchor: (() -> SurfaceAnchor?)? = null,
    internal val menuHandoff: SurfaceHandoff? = null,
    internal val bodyBackdrop: CoverBackdrop? = null,
    internal val onPageOpened: (() -> Unit)? = null,
)

/** The selected artist page takes geometry from the picker and retains the caller's commit callback. */
internal fun CatalogReturnTarget?.artistPickerReturn(): CatalogReturnTarget =
    CatalogReturnTarget(onPageOpened = this?.onPageOpened)

data class CatalogNavigationActions(
    val openArtist: (CatalogArtist) -> Unit = {},
    val openAlbum: (CatalogAlbum) -> Unit = {},
    val openPublicPlaylist: (PlatformPlaylist) -> Unit = {},
    val viewSongArtists: (Song, CatalogReturnTarget?) -> Unit = { _, _ -> },
    val viewSongAlbum: (Song, CatalogReturnTarget?) -> Unit = { _, _ -> },
    val viewSongComments: (Song) -> Unit = {},
    val isCurrentEntry: (String) -> Boolean = { true },
    val isCurrentDetail: (String) -> Boolean = { false },
)

val LocalCatalogNavigation = staticCompositionLocalOf { CatalogNavigationActions() }

// The modal carries its source Mini through the same retained scene as the picker.
// Suppress only that owner's ordinary chrome, including while its child is visible.
internal val LocalArtistPickerPlaybackOwner = staticCompositionLocalOf<String?> { null }

/** Stable identity survives the originating list being recomposed on return. */
@Composable
internal fun Modifier.catalogEntrySource(key: String, cornerRadius: Dp = 24.dp, artworkOnly: Boolean = false): Modifier =
    surfaceReturnTarget("catalog:$key", cornerRadius = cornerRadius, artworkOnly = artworkOnly)
        .trackSurfaceSource(captureBounds = true, cornerRadius = cornerRadius, artworkOnly = artworkOnly)

/** A whole tile can open from its artwork even when its text or accessibility action is clicked. */
@Composable
internal fun rememberCatalogEntryClickSource(key: String): () -> Unit {
    val source = LocalSurfaceSource.current
    val returnKey = "catalog:$key"
    return remember(source, returnKey) {
        {
            source.returnAnchor(returnKey)?.let { anchor ->
                source.recordAnchor(anchor) { source.returnAnchor(returnKey) }
            }
        }
    }
}

/** Delayed surface callbacks may complete after their source has left the back stack. */
@Composable
fun rememberSourceCatalogNavigation(): CatalogNavigationActions {
    val actions = LocalCatalogNavigation.current
    val owner = androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current as? androidx.navigation.NavBackStackEntry
    return remember(actions, owner) {
        fun valid() = owner == null ||
            (owner.lifecycle.currentState != androidx.lifecycle.Lifecycle.State.DESTROYED && actions.isCurrentEntry(owner.id))
        actions.copy(
            openArtist = { if (valid()) actions.openArtist(it) },
            openAlbum = { if (valid()) actions.openAlbum(it) },
            openPublicPlaylist = { if (valid()) actions.openPublicPlaylist(it) },
            viewSongArtists = { song, returnTarget -> if (valid()) actions.viewSongArtists(song, returnTarget) },
            viewSongAlbum = { song, returnTarget -> if (valid()) actions.viewSongAlbum(song, returnTarget) },
            viewSongComments = { if (valid()) actions.viewSongComments(it) },
        )
    }
}

internal data class CatalogEntryState(
    val song: Song? = null,
    val loading: Boolean = false,
    val artists: List<CatalogArtist> = emptyList(),
    val error: String? = null,
    val albumRequest: Boolean = false,
    val destination: CatalogEntryDestination? = null,
)

internal sealed interface CatalogEntryDestination {
    val stableKey: String
    data class Artist(val value: CatalogArtist) : CatalogEntryDestination {
        override val stableKey get() = value.stableKey
    }
    data class Album(val value: CatalogAlbum) : CatalogEntryDestination {
        override val stableKey get() = value.stableKey
    }
}

@HiltViewModel
class CatalogEntryViewModel @Inject constructor(private val repository: MusicCatalogRepository, savedState: androidx.lifecycle.SavedStateHandle) : ViewModel() {
    internal val state = MutableStateFlow(CatalogEntryState())
    internal fun selectArtist(artist: CatalogArtist) { state.value = state.value.copy(destination = CatalogEntryDestination.Artist(artist)) }
    private var job: Job? = null
    private var generation = 0
    init {
        val request = CatalogRoutes.decodeSong(savedState.get<String>("request"))
        if (request?.selectedArtist != null) state.value = CatalogEntryState(
            song = request.song, destination = CatalogEntryDestination.Artist(request.selectedArtist),
        )
        else if (request != null) {
            // Use the same verified reference the repository would return without a network read.
            val knownAlbum = if (request.album) request.song.knownCatalogReferences().album else null
            if (knownAlbum != null) state.value = CatalogEntryState(
                song = request.song, albumRequest = true, destination = CatalogEntryDestination.Album(knownAlbum),
            ) else resolve(request.song, request.album)
        }
        else state.value = CatalogEntryState(error = "资料信息已失效，请返回重试")
    }
    internal fun accepts(token: Int): Boolean = token == generation

    fun viewArtists(song: Song) = resolve(song, album = false)
    fun viewAlbum(song: Song) = resolve(song, album = true)
    fun retry() { state.value.song?.let { resolve(it, state.value.albumRequest) } }
    fun dismiss() {
        generation++
        job?.cancel()
        job = null
        state.value = CatalogEntryState()
    }

    private fun resolve(song: Song, album: Boolean) {
        dismiss()
        if (!song.source.supportsArtistCatalog) return
        val token = generation
        state.value = CatalogEntryState(song = song, loading = true, albumRequest = album)
        job = viewModelScope.launch {
            try {
                if (album) {
                    val target = repository.resolveSongAlbum(song)
                        ?: throw CatalogLoadException("这首歌曲暂未提供可查看的专辑")
                    if (token == generation) {
                        state.value = state.value.copy(loading = false, destination = CatalogEntryDestination.Album(target))
                    }
                } else {
                    val artists = repository.resolveSongArtists(song)
                    if (artists.isEmpty()) throw CatalogLoadException("这首歌曲暂未提供可查看的歌手")
                    if (token == generation) {
                        if (artists.size == 1) {
                            state.value = state.value.copy(loading = false, destination = CatalogEntryDestination.Artist(artists.single()))
                        } else state.value = CatalogEntryState(song = song, artists = artists)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (token == generation) state.value = CatalogEntryState(
                    song = song, albumRequest = album,
                    error = (error as? CatalogLoadException)?.message ?: "资料加载失败，请检查网络后重试",
                )
            }
        }
    }
}

@Composable
internal fun CatalogNavigationHost(
    onOpenArtist: (CatalogArtist) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    onOpenPublicPlaylist: (PlatformPlaylist) -> Unit,
    onPrepareSongOpen: (Song, Boolean, GlassDialogPageHandoff?, CatalogReturnTarget?) -> ((CatalogArtist?) -> Unit),
    routeKey: String?,
    entryKeyProvider: () -> String?,
    currentDetailMatches: (String) -> Boolean,
    liveEntryKeys: Set<String>,
    visibleEntryKeys: Set<String>,
    glassColor: Color,
    commentsVisibilityRequest: MutableState<Boolean>? = null,
    hasSourcePlaybackBar: (String) -> Boolean = { false },
    sourcePlaybackBar: @Composable (String, Modifier) -> Unit = { _, _ -> },
    content: @Composable () -> Unit,
) {
    val currentArtist by rememberUpdatedState(onOpenArtist)
    val currentAlbum by rememberUpdatedState(onOpenAlbum)
    val currentPublicPlaylist by rememberUpdatedState(onOpenPublicPlaylist)
    val prepareSongOpen by rememberUpdatedState(onPrepareSongOpen)
    val currentEntryKey by rememberUpdatedState(entryKeyProvider)
    val currentDetail by rememberUpdatedState(currentDetailMatches)
    val artistPicker: CatalogArtistPickerViewModel = hiltViewModel(key = "catalog_artist_picker")
    val pickerState by artistPicker.state.collectAsStateWithLifecycle()
    var artistRequestOwner by remember { mutableStateOf<String?>(null) }
    var artistSourceHasPlaybackBar by remember { mutableStateOf(false) }
    val currentHasSourcePlaybackBar by rememberUpdatedState(hasSourcePlaybackBar)
    var pendingArtistOpen by remember { mutableStateOf<((CatalogArtist?) -> Unit)?>(null) }
    var artistMenuHandoff by remember { mutableStateOf<SurfaceHandoff?>(null) }
    var artistPickerBackdrop by remember { mutableStateOf<CoverBackdrop?>(null) }
    var artistPickerInstance by remember { mutableStateOf<CatalogReturnTarget?>(null) }
    var artistPickerInput by remember { mutableStateOf(GlassPanelInputHandoff()) }
    var artistPickerPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    val source = LocalSurfaceSource.current
    fun cancelArtistMenu() {
        artistMenuHandoff?.let { handoff ->
            if (handoff.retainForReturn && handoff.returningToParent) handoff.finishReturn()
            else handoff.complete()
        }
        artistMenuHandoff = null
        artistPickerBackdrop = null
        artistPickerInstance = null
    }
    DisposableEffect(Unit) { onDispose { cancelArtistMenu() } }
    var commentsSong by remember { mutableStateOf<Song?>(null) }
    SideEffect { commentsVisibilityRequest?.value = commentsSong != null }
    DisposableEffect(commentsVisibilityRequest) {
        onDispose { commentsVisibilityRequest?.value = false }
    }
    // Retain the initiating menu's isolated body, not the host's root tint. The picker
    // is a sibling of that producer, so neither it nor the retained menu is sampled.
    // Without a safe caller-owned capture, leave the actual page visible under the dim.
    // Replaying the root tint full-screen would erase it again.
    val pickerBackground = artistPickerBackdrop?.let { it.liveBodyLookup?.invoke() ?: it }
    val pickerHandoff = artistRequestOwner?.let { rememberGlassDialogPageHandoff(it) }
    val currentPickerHandoff by rememberUpdatedState(pickerHandoff)
    LaunchedEffect(pickerState.song?.stableKey, artistRequestOwner) {
        // The Activity ViewModel survives recreation; live window layers and owners do not.
        if (pickerState.song != null && artistRequestOwner == null) {
            artistPicker.dismiss()
            pendingArtistOpen = null
            cancelArtistMenu()
        }
    }
    LaunchedEffect(routeKey) { commentsSong = null }
    LaunchedEffect(routeKey, liveEntryKeys, visibleEntryKeys, pickerHandoff?.destinationOwner) {
        val owner = artistRequestOwner ?: return@LaunchedEffect
        val destination = pickerHandoff?.destinationOwner
        if (owner !in liveEntryKeys || destination == null && routeKey != owner && pickerHandoff?.pending != true) {
            pickerHandoff?.dispose()
            artistPicker.dismiss()
            artistRequestOwner = null
            pendingArtistOpen = null
            cancelArtistMenu()
        } else if (destination != null && routeKey == owner && destination !in liveEntryKeys) {
            // The pop is committed. Prepare the live card while the departing
            // page and the frozen underlay keep their existing drawing paths.
            pickerHandoff.restoreSource(departureVisible = destination in visibleEntryKeys)
        }
    }
    val navigation = remember {
        CatalogNavigationActions(
            isCurrentEntry = { it == currentEntryKey() },
            isCurrentDetail = { currentDetail(it) },
            openArtist = { currentArtist(it) },
            openAlbum = { currentAlbum(it) },
            openPublicPlaylist = { currentPublicPlaylist(it) },
            viewSongArtists = artists@{ song, returnTarget ->
                val owner = currentEntryKey()
                val retained = artistPickerPanel
                val currentState = artistPicker.state.value
                if (owner != null && owner == artistRequestOwner &&
                    currentState.song?.stableKey == song.stableKey && currentState.showPicker &&
                    currentPickerHandoff?.interactive == true && retained != null &&
                    artistPickerInput.returningToBrowse && artistPickerInput.reopen()) {
                    // Same real selector: re-grab its current pose, not a new resolver/clock.
                    // A menu has a new parent lease; a direct artist link has no parent to adopt.
                    source.claimHandoff()?.let { incoming ->
                        if (retained.adoptRetainedHandoff(incoming)) {
                            artistMenuHandoff?.takeUnless { it === incoming }?.complete()
                            artistMenuHandoff = incoming
                        } else incoming.complete()
                    }
                    return@artists
                }
                cancelArtistMenu()
                val menu = source.claimHandoff()
                if (owner == null) {
                    menu?.complete()
                    artistPicker.dismiss()
                    pendingArtistOpen = null
                    artistRequestOwner = null
                    return@artists
                }
                artistPickerInstance = returnTarget.artistPickerReturn()
                artistPickerInput = GlassPanelInputHandoff()
                artistPickerPanel = null
                artistMenuHandoff = menu
                artistRequestOwner = owner
                artistSourceHasPlaybackBar = currentHasSourcePlaybackBar(owner)
                artistPickerBackdrop = returnTarget?.bodyBackdrop
                val target = if (menu == null) returnTarget else CatalogReturnTarget(
                    menu.returnAnchor ?: returnTarget?.anchor ?: source.recentAnchorReturnTarget(), menu,
                    returnTarget?.bodyBackdrop, onPageOpened = returnTarget?.onPageOpened)
                pendingArtistOpen = prepareSongOpen(song, false, null, target)
                artistPicker.viewArtists(song)
            },
            viewSongAlbum = { song, returnTarget ->
                val menu = source.claimHandoff()
                val target = if (menu == null) returnTarget else CatalogReturnTarget(
                    menu.returnAnchor ?: returnTarget?.anchor ?: source.recentAnchorReturnTarget(), menu,
                    returnTarget?.bodyBackdrop, onPageOpened = returnTarget?.onPageOpened)
                prepareSongOpen(song, true, null, target)(null)
            },
            viewSongComments = { if (it.supportsSongComments()) commentsSong = it },
        )
    }
    LaunchedEffect(pickerState.singleArtist) {
        val artist = pickerState.singleArtist ?: return@LaunchedEffect
        if (pickerState.showPicker) return@LaunchedEffect
        val song = pickerState.song ?: return@LaunchedEffect
        if (artistRequestOwner == currentEntryKey()) {
            val open = pendingArtistOpen
            pendingArtistOpen = null
            // Ownership transfers to the destination entry, not this resolver's cleanup.
            artistMenuHandoff = null
            artistPickerBackdrop = null
            artistPickerInstance = null
            artistPicker.dismiss()
            artistRequestOwner = null
            open?.invoke(artist)
        } else { pendingArtistOpen = null; artistPicker.dismiss(); artistRequestOwner = null; cancelArtistMenu() }
    }
    val pickerPlaybackOwner = artistRequestOwner?.takeIf {
        artistSourceHasPlaybackBar && pickerState.song != null && pickerState.showPicker && pickerHandoff != null
    }
    CompositionLocalProvider(
        LocalCatalogNavigation provides navigation,
        LocalArtistPickerPlaybackOwner provides pickerPlaybackOwner,
        // A selected-song comment window covers this page. Its own sheets remain
        // siblings below: only the underlying page's decorative text is paused.
        LocalDecorativeMotionAllowed provides (LocalDecorativeMotionAllowed.current && commentsSong == null),
    ) { content() }
    // Until identities arrive there is no Dialog to own Back. Cancel this pending
    // request before the underlying page handles Back or a late result can navigate.
    BackHandler(enabled = pickerState.loading && !pickerState.showPicker && artistRequestOwner != null) {
        pendingArtistOpen = null
        artistPicker.dismiss()
        pickerHandoff?.dispose()
        artistRequestOwner = null
        cancelArtistMenu()
    }
    val shownPickerInstance = artistPickerInstance
    val shownPickerOwner = artistRequestOwner
    val shownPickerSong = pickerState.song?.stableKey
    if (pickerState.song != null && pickerState.showPicker && pickerHandoff != null &&
        shownPickerInstance != null) key(pickerHandoff, shownPickerInstance) {
        val reportPanel = remember(shownPickerInstance) {
            { panel: GlassPanelMotion ->
                if (artistPickerInstance === shownPickerInstance && artistRequestOwner == shownPickerOwner)
                    artistPickerPanel = panel
                val unregister: () -> Unit = {
                    if (artistPickerPanel === panel) artistPickerPanel = null
                }
                unregister
            }
        }
        CompositionLocalProvider(
            LocalCoverBackdrop provides pickerBackground,
            LocalPopupCoverBackdrop provides pickerBackground,
            LocalGlassBackgroundBackdrop provides pickerBackground,
            LocalExternalGlassPanelHandoff provides artistMenuHandoff,
        ) {
        CatalogArtistPickerDialog(pickerState, glassColor,
            onRetry = {
                if (artistPickerInstance === shownPickerInstance && artistRequestOwner == shownPickerOwner &&
                    artistPicker.state.value.song?.stableKey == shownPickerSong) artistPicker.retry()
            },
            onDismiss = {
                // A superseded card's final callback cannot dismiss a newer request.
                if (artistPickerInstance === shownPickerInstance && artistRequestOwner == shownPickerOwner) {
                    pendingArtistOpen = null
                    artistPicker.dismiss()
                    artistRequestOwner = null
                    artistPickerPanel = null
                    cancelArtistMenu()
                }
            },
            pageHandoff = pickerHandoff,
            inputHandoff = artistPickerInput,
            onPanelReady = reportPanel,
            backgroundPlaybackBar = pickerPlaybackOwner?.let { owner ->
                { modifier -> sourcePlaybackBar(owner, modifier) }
            },
            onArtist = { artist ->
                val song = artistPicker.state.value.song
                if (song != null && artistPickerInstance === shownPickerInstance &&
                    artistRequestOwner == shownPickerOwner && artistRequestOwner == currentEntryKey() &&
                    artistPicker.state.value.artists.any { it.stableKey == artist.stableKey }) {
                    val single = artistPicker.state.value.singleArtist != null
                    val open = if (single) pendingArtistOpen else prepareSongOpen(song, false, pickerHandoff, shownPickerInstance)
                    pendingArtistOpen = null
                    if (single) {
                        artistPicker.dismiss()
                        artistRequestOwner = null
                        artistMenuHandoff = null
                        artistPickerBackdrop = null
                        artistPickerInstance = null
                    }
                    open?.invoke(artist)
                }
            })
        }
    }
    commentsSong?.let { song ->
        key(song.stableKey) { SelectedSongCommentsSheet(song, glassColor, onDismiss = { commentsSong = null }) }
    }
}

internal data class CatalogSongLinks(val artist: Boolean, val album: Boolean) {
    val any: Boolean get() = artist || album
}

internal fun Song.catalogSongLinks(known: SongCatalogReferences = knownCatalogReferences()): CatalogSongLinks {
    val canReadCredits = source != MusicSource.QISHUI || remoteId?.let(::isQishuiCatalogId) == true
    return CatalogSongLinks(
        artist = source.supportsArtistCatalog && (canReadCredits || known.artists.isNotEmpty()),
        album = source.supportsAlbumCatalog && (canReadCredits || known.album != null),
    )
}

/** Used by all account playlists and mixed-source saved lists. Playback permissions do not hide metadata. */
@Composable
fun CatalogSongMenuItems(song: Song, onDismiss: () -> Unit, includeComments: Boolean = true,
    preparePageReturn: (() -> (() -> Unit)?)? = null) {
    if (!song.source.supportsArtistCatalog) return
    val navigation = rememberSourceCatalogNavigation()
    val menuReturn = LocalGlassMenuReturnTarget.current
    val retainMenu = LocalGlassMenuRetainsChildren.current
    // Dropdown supplies its body-only capture here; never capture an ancestor
    // NavHost containing this picker or persist this live GraphicsLayer handle.
    val bodyBackdrop = LocalCoverBackdrop.current
    fun openPage(open: (Song, CatalogReturnTarget?) -> Unit) {
        val onPageOpened = preparePageReturn?.let { prepare -> prepare() ?: return }
        val target = if (menuReturn == null && onPageOpened == null) null else
            CatalogReturnTarget(menuReturn, bodyBackdrop = bodyBackdrop.takeIf { menuReturn != null }, onPageOpened = onPageOpened)
        open(song, target)
    }
    val known = remember(song) { song.knownCatalogReferences() }
    val links = remember(song, known) { song.catalogSongLinks(known) }
    val knownArtistsComplete = song.source != MusicSource.KUGOU ||
        song.platformData["catalog_artists_complete"] == "true"
    val sameArtist = knownArtistsComplete &&
        known.artists.singleOrNull()?.stableKey?.let(navigation.isCurrentDetail) == true
    val sameAlbum = known.album?.stableKey?.let(navigation.isCurrentDetail) == true
    if (includeComments) CatalogSongCommentsMenuItem(song, onDismiss)
    if (links.artist) DropdownMenuItem(
        // Keep the clicked row alive while resolution and the actual child expansion run.
        opensCatalogSurface = !sameArtist,
        text = { Text("查看歌手") }, leadingIcon = { Icon(Icons.Filled.Person, null) },
        onClick = {
            if (!retainMenu || sameArtist) onDismiss()
            if (!sameArtist) openPage(navigation.viewSongArtists)
        },
    )
    if (links.album) DropdownMenuItem(
        opensCatalogSurface = !sameAlbum,
        text = { Text("查看专辑") }, leadingIcon = { Icon(Icons.Filled.Album, null) },
        onClick = {
            if (!retainMenu || sameAlbum) onDismiss()
            if (!sameAlbum) openPage(navigation.viewSongAlbum)
        },
    )
}

@Composable
internal fun CatalogSongCommentsMenuItem(song: Song, onDismiss: () -> Unit) {
    if (!song.supportsSongComments()) return
    val navigation = rememberSourceCatalogNavigation()
    val retainMenu = LocalGlassMenuRetainsChildren.current
    DropdownMenuItem(
        text = { Text("评论区") }, leadingIcon = { Icon(Icons.Filled.ChatBubbleOutline, null) },
        opensChildSurface = true,
        childSurfaceKey = "comments:${song.stableKey}",
        onClick = {
            if (!retainMenu) onDismiss()
            navigation.viewSongComments(song)
        },
    )
}

@Composable
fun Modifier.catalogArtistLink(song: Song?): Modifier {
    val navigation = rememberSourceCatalogNavigation()
    val source = LocalSurfaceSource.current
    val bodyBackdrop = LocalPopupCoverBackdrop.current ?: LocalGlassBackgroundBackdrop.current
    val artistLink = remember(song) { song?.catalogSongLinks()?.artist == true }
    return if (song != null && artistLink) {
        surfaceReturnTarget("artist:${song.stableKey}").trackSurfaceSource(captureBounds = true)
            .clickable(role = Role.Button, onClickLabel = "查看歌手") {
                // Semantic clicks have no DOWN sample; seed the same actual card before preparation.
                val key = "artist:${song.stableKey}"
                source.returnAnchor(key)?.let { anchor ->
                    source.recordAnchor(anchor) { source.returnAnchor(key) }
                }
                navigation.viewSongArtists(song, CatalogReturnTarget(
                    { source.returnAnchor(key) }, bodyBackdrop = bodyBackdrop))
            }
    } else this
}
