package com.songguomusic.app.data.remote

import androidx.lifecycle.ViewModel
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.screens.settings.DedicatedNeteaseSourceViewModel
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import sun.reflect.ReflectionFactory

class DedicatedAccountWriteTest {
    // Run the real launch bodies with an observable scope, without Android Main or the
    // unrelated download/legacy account services initialized by the screen constructor.
    private fun AccountStorageFixture.viewModel(repo: QishuiPlaybackAccountRepository): DedicatedNeteaseSourceViewModel {
        val type = DedicatedNeteaseSourceViewModel::class.java
        val constructor = ReflectionFactory.getReflectionFactory().newConstructorForSerialization(
            type, ViewModel::class.java.getConstructor(CoroutineScope::class.java),
        )
        val vm = constructor.newInstance(scope + Dispatchers.Unconfined) as DedicatedNeteaseSourceViewModel
        type.getDeclaredField("settingsRepository").apply { isAccessible = true }.set(vm, settings)
        type.getDeclaredField("qishuiPlaybackAccountRepository").apply { isAccessible = true }.set(vm, repo)
        return vm
    }

    @Test fun failedSwitchesAndLogoutKeepBindingAndReportEachFailure() = storageTest {
        val repo = repository()
        repo.importCookie("sessionid=test").getOrThrow()
        settings.setPrivatePlaybackAccountEnabled(true)
        repo.isDedicatedPlaybackActive.first { it }
        repo.status.first { it == DedicatedPlaybackAccountStatus.ACTIVE }
        val original = auth.saved.value
        val vm = viewModel(repo)

        suspend fun failWrite(store: FaultStore, message: String, action: () -> Unit) {
            store.writer = null
            store.writeFailure = IOException()
            action()
            val writer = requireNotNull(store.writer)
            writer.join()
            assertFalse(writer.isCancelled)
            val notice = AppNoticeCenter.notices.first()
            assertTrue(notice.failure)
            assertTrue(notice.message.contains(message))
            assertTrue(settings.qishuiDedicatedPlaybackAccountEnabled.first())
            assertTrue(settings.privatePlaybackAccountEnabled.first())
            assertEquals(original, auth.saved.value)
            assertEquals("42", repo.activeSession()?.profile?.userId)
            assertEquals(DedicatedPlaybackAccountStatus.ACTIVE, repo.status.value)
            assertTrue(repo.isDedicatedPlaybackActive.value)
        }
        failWrite(switches, "切换开关失败") { vm.setQishuiEnabled(false) }
        failWrite(switches, "切换开关失败") { vm.setEnabled(false) }
        failWrite(auth, "退出专属账号失败") { vm.clearSession(MusicSource.QISHUI) }
    }

    @Test fun cancellationCancelsEachViewModelWriterWithoutPostingFailure() = storageTest {
        val repo = repository()
        repo.importCookie("sessionid=test").getOrThrow()
        val vm = viewModel(repo)
        val notice = scope.async(start = CoroutineStart.UNDISPATCHED) { AppNoticeCenter.notices.first() }
        suspend fun cancelWrite(store: FaultStore, action: () -> Unit) {
            store.writer = null
            store.writeFailure = CancellationException()
            action()
            val writer = requireNotNull(store.writer)
            writer.join()
            assertTrue(writer.isCancelled)
        }
        cancelWrite(switches) { vm.setQishuiEnabled(false) }
        cancelWrite(switches) { vm.setEnabled(false) }
        cancelWrite(auth) { vm.clearSession(MusicSource.QISHUI) }
        assertFalse(notice.isCompleted)
        notice.cancelAndJoin()
        assertEquals("42", repo.activeSession()?.profile?.userId)
    }
}
