package com.songguomusic.app.data.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CompletedDownloadFileAvailability(
    private val tasks: StateFlow<List<DownloadTask>>,
    private val scope: CoroutineScope,
    private val isUriAccessible: (String) -> Boolean,
) {
    private val probes = Dispatchers.IO.limitedParallelism(4)
    private val stateLock = Any()
    private var refreshing = false
    private var pendingRefresh: CompletableDeferred<Unit>? = null
    private val missingIds = MutableStateFlow<Set<String>>(emptySet())
    val missingFileTaskIds: StateFlow<Set<String>> = missingIds.asStateFlow()

    fun updateCompletedTasks(update: () -> Unit) = synchronized(stateLock) {
        update()
        val previouslyMissing = missingIds.value
        publishMissingIds { it.taskId in previouslyMissing }
    }

    suspend fun refresh() {
        val completed = synchronized(stateLock) {
            if (refreshing) {
                pendingRefresh ?: CompletableDeferred<Unit>().also { pendingRefresh = it }
            } else {
                refreshing = true
                CompletableDeferred<Unit>().also { first -> scope.launch { refreshPending(first) } }
            }
        }
        completed.await()
    }

    private suspend fun refreshPending(first: CompletableDeferred<Unit>) {
        var completed = first
        while (true) {
            runCatching { probeCompletedFiles() }.fold(
                onSuccess = { completed.complete(Unit) },
                onFailure = { completed.completeExceptionally(it) },
            )
            completed = synchronized(stateLock) {
                val next = pendingRefresh
                pendingRefresh = null
                if (next == null) refreshing = false
                next
            } ?: return
        }
    }

    private suspend fun probeCompletedFiles() {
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
