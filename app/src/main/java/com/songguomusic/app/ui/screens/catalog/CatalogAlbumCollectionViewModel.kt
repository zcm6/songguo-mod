package com.songguomusic.app.ui.screens.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.remote.catalog.AlbumCollectionRepository
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.ui.components.AppNoticeCenter
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

internal data class AlbumCollectionUiState(
    val albumKey: String = "",
    val owner: String? = null,
    val collected: Boolean? = null,
    val checking: Boolean = false,
    val mutating: Boolean = false,
    val error: String? = null,
)

private data class AlbumCollectionBinding(val album: CatalogAlbum?, val owner: String?, val revision: Long)

/** Unknown is distinct from uncollected. Only an explicit tap after a real read may write. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CatalogAlbumCollectionViewModel @Inject constructor(
    private val repository: AlbumCollectionRepository,
) : ViewModel() {
    private val album = MutableStateFlow<CatalogAlbum?>(null)
    private val refresh = MutableStateFlow(0L)
    private val mutableState = MutableStateFlow(AlbumCollectionUiState())
    internal val state: StateFlow<AlbumCollectionUiState> = mutableState.asStateFlow()
    private val mutableNotice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = mutableNotice.asStateFlow()
    private var generation = 0L
    private var mutation: Any? = null

    init {
        viewModelScope.launch {
            combine(album, refresh) { target, revision -> target to revision }
                .flatMapLatest { (target, revision) ->
                    if (target == null) flowOf(AlbumCollectionBinding(null, null, revision))
                    else repository.owner(target.source).map { AlbumCollectionBinding(target, it, revision) }
                        .catch { emit(AlbumCollectionBinding(target, null, revision)) }
                }.distinctUntilChanged().collectLatest { binding ->
                    val request = ++generation
                    val target = binding.album
                    val owner = binding.owner
                    mutableState.value = AlbumCollectionUiState(target?.stableKey.orEmpty(), owner,
                        checking = target != null && owner != null, mutating = mutation != null)
                    if (target == null || owner == null) return@collectLatest
                    try {
                        val collected = repository.isCollected(target, owner)
                        if (current(request, target, owner)) mutableState.update {
                            it.copy(collected = collected, checking = false, error = null)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (current(request, target, owner)) {
                            val message = safeMessage(error, "暂时无法读取专辑收藏状态，点击重试")
                            mutableState.update { it.copy(collected = null, checking = false, error = message) }
                            if (binding.revision > 0) {
                                mutableNotice.value = message
                                AppNoticeCenter.post(message, failure = true)
                            }
                        }
                    }
                }
        }
    }

    internal fun bind(target: CatalogAlbum?) {
        if (album.value?.stableKey == target?.stableKey) return
        ++generation
        mutableState.value = AlbumCollectionUiState(target?.stableKey.orEmpty(),
            checking = target != null, mutating = mutation != null)
        album.value = target
    }

    internal fun act(expectedAlbumKey: String) {
        val target = album.value ?: return
        val before = mutableState.value
        if (target.stableKey != expectedAlbumKey || before.albumKey != expectedAlbumKey ||
            before.checking || mutation != null) return
        val owner = before.owner ?: run {
            val message = "请先在音乐库登录${target.source.displayName}，再同步专辑收藏"
            mutableNotice.value = message
            AppNoticeCenter.post(message, failure = true)
            refresh.value++
            return
        }
        val previous = before.collected ?: run {
            refresh.value++
            return
        }
        val desired = !previous
        val request = generation
        val token = Any()
        mutation = token
        mutableState.update { it.copy(mutating = true, error = null) }
        viewModelScope.launch {
            try {
                repository.setCollected(target, desired, owner)
                if (current(request, target, owner)) {
                    mutableState.update { it.copy(collected = desired, checking = false, error = null) }
                    val message = if (desired) "已收藏到${target.source.displayName}的专辑" else "已取消${target.source.displayName}专辑收藏"
                    mutableNotice.value = message
                    AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                if (current(request, target, owner)) mutableState.update {
                    it.copy(collected = null, checking = false, error = "操作结果尚未确认，请重新读取收藏状态")
                }
                throw cancelled
            } catch (error: Exception) {
                if (current(request, target, owner)) {
                    val message = safeMessage(error, "操作结果尚未确认，请重新读取收藏状态")
                    mutableState.update { it.copy(collected = null, checking = false, error = message) }
                    mutableNotice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (mutation === token) {
                    mutation = null
                    mutableState.update { it.copy(mutating = false) }
                }
            }
        }
    }

    fun clearNotice() { mutableNotice.value = null }

    private fun current(request: Long, target: CatalogAlbum, owner: String): Boolean =
        generation == request && album.value?.stableKey == target.stableKey &&
            mutableState.value.albumKey == target.stableKey && mutableState.value.owner == owner

    private fun safeMessage(error: Exception, fallback: String): String =
        (error as? CatalogLoadException)?.message ?: fallback
}
