package com.songguomusic.app.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CreateAndCollectState(
    val name: String = "",
    val busy: Boolean = false,
    val created: Boolean = false,
    val complete: Boolean = false,
    val uncertainCreation: Boolean = false,
    val accountChanged: Boolean = false,
    val error: String? = null,
)

/** Both stages belong to the displayed account. A retry reuses the confirmed server ID. */
internal class CreateAndCollectOperation<T : Any>(
    private val expectedOwner: String,
    private val account: suspend () -> String?,
    private val create: suspend (name: String, owner: String, confirmed: (T) -> Unit) -> Unit,
    private val add: suspend (target: T, owner: String) -> Unit,
    val validationError: String? = null,
    restoredSubmission: Boolean = false,
) {
    private val mutable = MutableStateFlow(CreateAndCollectState(
        uncertainCreation = restoredSubmission,
        error = if (restoredSubmission) "上次操作已中断，请返回歌单列表刷新后核对。" else validationError,
    ))
    val state = mutable.asStateFlow()
    private var target: T? = null

    suspend fun submit(name: String) {
        val previous = state.value
        if (validationError != null || previous.busy || previous.complete || previous.uncertainCreation || previous.accountChanged) return
        val normalized = name.trim()
        if (normalized.isEmpty()) {
            mutable.compareAndSet(previous, previous.copy(error = "请输入歌单名称"))
            return
        }
        val busy = previous.copy(busy = true, error = null, name = if (previous.created) previous.name else normalized)
        if (!mutable.compareAndSet(previous, busy)) return
        var attemptedCreate = false
        try {
            if (!hasDisplayedAccount()) return
            if (target == null) {
                attemptedCreate = true
                create(normalized, expectedOwner) { confirmed ->
                    target = confirmed
                    mutable.value = state.value.copy(created = true)
                }
                checkNotNull(target) { "创建结果尚未确认" }
                if (!hasDisplayedAccount()) return
            }
            add(checkNotNull(target), expectedOwner)
            if (hasDisplayedAccount()) mutable.value = state.value.copy(complete = true)
        } catch (error: Exception) {
            val uncertain = attemptedCreate && target == null
            mutable.value = state.value.copy(
                uncertainCreation = uncertain,
                error = when {
                    target != null -> "歌单已创建，歌曲尚未确认收藏成功。可重试收藏。"
                    uncertain -> "创建结果尚未确认，请返回歌单列表刷新后核对。"
                    else -> "暂时无法读取账号，请稍后重试"
                },
            )
            if (error is CancellationException) throw error
        } finally {
            mutable.value = state.value.copy(busy = false)
        }
    }

    private suspend fun hasDisplayedAccount(): Boolean {
        if (expectedOwner.isNotBlank() && account() == expectedOwner) return true
        mutable.value = state.value.copy(accountChanged = true, error = "登录账号已改变，请返回原账号核对歌单")
        return false
    }
}
