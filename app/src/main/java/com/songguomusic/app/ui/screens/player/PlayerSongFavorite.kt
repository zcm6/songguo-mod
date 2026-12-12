package com.songguomusic.app.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.QueueSongFavorite
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

internal data class PlayerFavoriteAccount(val id: String, val credentialGeneration: String? = null) {
    /** An unresolved Qishui profile can acquire its real ID within the same login. */
    fun accepts(displayed: QueueSongFavorite): Boolean = credentialGeneration == displayed.credentialGeneration &&
        (id.takeIf(String::isNotBlank) == displayed.owner || (displayed.owner == null && credentialGeneration != null))

    fun favorite(liked: Boolean?) = QueueSongFavorite(id.takeIf(String::isNotBlank), credentialGeneration, liked)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun playerAccountFavorite(
    owners: Flow<PlayerFavoriteAccount?>,
    observe: (PlayerFavoriteAccount) -> Flow<Boolean?>,
): Flow<QueueSongFavorite> = owners.distinctUntilChanged().flatMapLatest { owner ->
    flow {
        emit(owner?.favorite(null) ?: QueueSongFavorite(null, null, null))
        if (owner == null) return@flow
        observe(owner).collect { liked ->
            if (owners.first() == owner) emit(owner.favorite(liked))
        }
    }
}.buffer(0).distinctUntilChanged()

/** Cancel the pending read or write if the rendered track or login leaves, including while inside the repository. */
internal suspend fun whilePlayerTarget(current: Flow<Boolean>, action: suspend () -> Unit) = coroutineScope {
    if (!current.first()) return@coroutineScope
    val guard = launch(start = CoroutineStart.UNDISPATCHED) {
        if (current.firstOrNull { !it } == false) this@coroutineScope.cancel()
    }
    try {
        ensureActive()
        action()
    } finally {
        guard.cancel()
    }
}

@Composable
internal fun rememberPlayerSongFavorite(song: Song?, viewModel: NowPlayingViewModel): QueueSongFavorite? {
    if (song == null) return null
    return key(viewModel, song.platformRowKey()) {
        val states = remember { viewModel.songFavorite(song) }
        val favorite by states.collectAsStateWithLifecycle(initialValue = null)
        favorite
    }
}
