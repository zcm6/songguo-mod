package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongAliases
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.remote.catalog.qqPlaybackPayFlag
import com.songguomusic.app.util.SuspendingLruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Display evidence only. A badge never supplies a stream or decides whether the account can play. */
internal class QqPlaybackBadgeObservations {
    private data class Observation(
        val account: String?, val generation: String?, val track: QqSongIdentifiers, val paid: Boolean,
        val onlyWhenMissing: Boolean = false,
    )
    private data class Lookup(val account: String, val generation: String?, val track: QqSongIdentifiers, val songType: Int)
    private data class CatalogPrice(val track: QqSongIdentifiers, val paid: Boolean?)
    private val observations = MutableStateFlow<List<Observation>>(emptyList())
    private val priceReads = SuspendingLruCache<Lookup, CatalogPrice>(capacity = 256, maxAgeMs = 2 * 60_000L)
    private val catalogSlots = Semaphore(3)

    suspend fun readMissingPrice(
        account: String, generation: String?, song: Song,
        load: suspend (Song) -> Song, stillCurrent: suspend () -> Boolean,
    ) {
        val ids = song.qqSongIdentifiers()
        if (song.qqPlaybackPayFlag() != null || (ids.id == null && ids.mid == null)) return
        val key = Lookup(account, generation, ids, song.platformData["songtype"]?.toIntOrNull() ?: 0)
        try {
            val price = priceReads.getOrLoad(key) {
                val detail = catalogSlots.withPermit { load(song) }
                val found = detail.qqSongIdentifiers()
                if (!ids.matches(found)) return@getOrLoad null
                CatalogPrice(QqSongIdentifiers(found.id ?: ids.id, found.mid ?: ids.mid), detail.qqPlaybackPayFlag())
            } ?: return
            val paid = price.paid ?: return
            if (stillCurrent()) publish(Observation(account, generation, price.track, paid, onlyWhenMissing = true))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Visible rows remain usable when optional catalog metadata is unavailable.
        }
    }

    fun record(account: String?, generation: String?, selected: Song, result: RemoteMusicRepository.PlaybackResolution) {
        if (selected.source != MusicSource.QQ || result.externalStarted) return
        val observed = result.observedSong ?: result.song ?: return
        val selectedIds = selected.qqSongIdentifiers()
        val observedIds = observed.qqSongIdentifiers()
        if (!selectedIds.matches(observedIds)) return
        val paid = observed.qqPlaybackPayFlag() ?: return
        // An echo of the submitted row supplies no new evidence. A live denial can confirm a prior badge.
        if (!result.vipRequired && paid == selected.qqPlaybackPayFlag()) return
        val track = QqSongIdentifiers(observedIds.id ?: selectedIds.id, observedIds.mid ?: selectedIds.mid)
        publish(Observation(account, generation, track, paid))
    }

    private fun publish(entry: Observation) {
        observations.update { previous ->
            if (entry.onlyWhenMissing && previous.any { !it.onlyWhenMissing && it.account == entry.account &&
                    it.generation == entry.generation && it.track.matches(entry.track) }) return@update previous
            val prior = previous.indexOfLast { it.account == entry.account && it.generation == entry.generation && it.track == entry.track }
            if (previous.getOrNull(prior) == entry) previous
            else previous.filterIndexed { index, _ -> index != prior }.takeLast(255) + entry
        }
    }

    fun applyTo(rows: Flow<List<Song>>, sessions: Flow<PlatformSession?>): Flow<List<Song>> {
        val scoped = combine(observations, sessions) { entries, session ->
            val account = session?.takeIf { it.loggedIn }?.userId
            val generation = session?.credentialGenerationOrNull
            entries.filter { it.account == account && it.generation == generation }
        }.distinctUntilChanged()
        return combine(rows, scoped) { songs, entries ->
            if (entries.isEmpty() || songs.none { it.source == MusicSource.QQ }) return@combine songs
            val aliases = QqSongAliases()
            entries.forEach { aliases.observe(it.track) }
            val rowIds = songs.map { it.qqSongIdentifiers().also(aliases::observe) }
            val flags = buildMap {
                entries.forEach { entry -> aliases.resolve(entry.track)?.let { put(it, entry) } }
            }
            songs.mapIndexed { index, song ->
                val flag = flags[aliases.resolve(rowIds[index])] ?: return@mapIndexed song
                val known = song.qqPlaybackPayFlag()
                if (known == flag.paid || flag.onlyWhenMissing && known != null) song
                else song.copy(platformData = song.platformData + ("pay_play" to if (flag.paid) "1" else "0"))
            }
        }.flowOn(Dispatchers.Default)
    }
}
