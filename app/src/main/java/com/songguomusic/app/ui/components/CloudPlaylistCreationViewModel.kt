package com.songguomusic.app.ui.components

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.repository.CreateAndCollectOperation
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

internal fun canCreateCloudPlaylist(source: MusicSource) = source in setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.PLUGIN)
internal data class CreatedCollection(val id: String, val platform: PlatformPlaylist? = null)
internal data class PluginPlaylistAccess(val scope: String, val canCreate: Boolean)

@HiltViewModel
class CloudPlaylistCreationViewModel @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val plugins: MusicPluginRepository,
    private val pluginApp: PluginAppRepository,
) : ViewModel() {
    internal val pluginAccess = combine(plugins.store.plugins, plugins.accountChanges.onStart { emit("") }) { installed, _ ->
        installed.filter { it.enabled }.associate { plugin ->
            val capabilities = plugin.capabilities
            plugin.manifest.id to PluginPlaylistAccess(
                scope = plugins.accountScope(plugin.manifest.id),
                canCreate = "createPlaylist" in capabilities && "addToPlaylist" in capabilities &&
                    ("signIn" !in capabilities || plugins.isSignedIn(plugin.manifest.id)),
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val operations = mutableMapOf<String, CreateAndCollectOperation<CreatedCollection>>()

    internal fun operation(id: String, song: Song, expectedOwner: String, restoredSubmission: Boolean) = operations.getOrPut(id) {
        require(canCreateCloudPlaylist(song.source))
        val neteaseId = song.neteaseServiceId()
        CreateAndCollectOperation<CreatedCollection>(
            expectedOwner = expectedOwner,
            account = { currentOwner(song) },
            validationError = if (song.source == MusicSource.NETEASE && neteaseId == null) "缺少有效的网易云歌曲标识" else null,
            restoredSubmission = restoredSubmission,
            create = { name, owner, confirmed ->
                when (song.source) {
                    MusicSource.PLUGIN -> {
                        val source = pluginApp.source(checkNotNull(song.pluginId))
                        check(platforms.pluginSongAccountOwner(song) == owner) { "音源账号已变化，请重新打开" }
                        val created = pluginApp.createPlaylist(source.id, name, expectedScope = source.scope)
                        confirmed(CreatedCollection(created.id, created))
                    }
                    MusicSource.NETEASE -> netease.createPlaylist(name, expectedOwner = owner) { confirmed(CreatedCollection(it.id.toString())) }
                    else -> platforms.createPlaylist(song.source, name, expectedOwner = owner) { confirmed(CreatedCollection(it.id, it)) }
                }
            },
            add = { target, owner ->
                if (song.source == MusicSource.NETEASE) {
                    check(netease.addSongToPlaylistConfirmed(target.id.toLong(), checkNotNull(neteaseId), song, expectedOwner = owner))
                } else {
                    platforms.addToPlaylist(checkNotNull(target.platform), song, expectedOwner = owner)
                }
                // The mutation is confirmed. A catalogue refresh only supplies the updated count and artwork.
                try {
                    if (song.source == MusicSource.NETEASE) {
                        netease.loadPlaylistSongs(target.id.toLong(), forceRefresh = true, expectedOwner = owner)
                    } else if (currentOwner(song) == owner) {
                        platforms.loadPlaylists(song.source, forceRefresh = true, pluginId = song.pluginId)
                    }
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                }
            },
        )
    }

    private suspend fun currentOwner(song: Song): String? = when (song.source) {
        MusicSource.NETEASE -> netease.session.first()?.profile?.userId?.toString()
        MusicSource.PLUGIN -> {
            val source = pluginApp.source(checkNotNull(song.pluginId))
            if (source.accountId.isNullOrBlank() && "signIn" in source.capabilities) null else platforms.pluginSongAccountOwner(song)
        }
        else -> platforms.session(song.source).first()?.takeIf { it.loggedIn }?.userId
    }

    internal fun submit(id: String, name: String) {
        val operation = operations[id] ?: return
        viewModelScope.launch { operation.submit(name) }
    }

    internal fun forget(id: String) { operations.remove(id) }
}
