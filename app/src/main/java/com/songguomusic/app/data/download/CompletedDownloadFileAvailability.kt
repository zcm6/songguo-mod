package com.songguomusic.app.data.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class CompletedDownloadFileAvailability(
    private val tasks: StateFlow<List<DownloadTask>>,
    private val isUriAccessible: (String) -> Boolean,
) {
    private val probes = Dispatchers.IO.limitedParallelism(4)
    private val refreshLock = Mutex()
    private val stateLock = Any()
    private val missingIds = MutableStateFlow<Set<String>>(emptySet())
    val missingFileTaskIds: StateFlow<Set<String>> = missingIds.asStateFlow()

    fun updateCompletedTasks(update: () -> Unit) = synchronized(stateLock) {
        update()
        val previouslyMissing = missingIds.value
        publishMissingIds { it.taskId in previouslyMissing }
    }

    suspend fun refresh() = refreshLock.withLock {
        withContext(probes) {
            val inaccessible = tasks.value.asSequence()
                .filter { it.status == DownloadTaskStatus.COMPLETED }
                .mapNotNull { task ->
                    val uri = task.savedUri?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    async { task.takeUnless { isUriAccessible(uri) } }
                }
                .toList()
                .awaitAll()
                .filterNotNull()
                .associate { it.taskId to it.savedUri }

            synchronized(stateLock) {
                // Apply a probe only to the same completed record and URI that were checked.
                publishMissingIds { inaccessible[it.taskId] == it.savedUri }
            }
        }
    }

    private fun publishMissingIds(isKnownMissing: (DownloadTask) -> Boolean) {
        missingIds.value = tasks.value.asSequence()
            .filter { it.status == DownloadTaskStatus.COMPLETED }
            .filter { it.savedUri.isNullOrBlank() || isKnownMissing(it) }
            .map { it.taskId }
            .toSet()
    }
}
