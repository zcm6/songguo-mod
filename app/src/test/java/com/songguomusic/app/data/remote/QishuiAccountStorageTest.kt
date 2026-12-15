package com.songguomusic.app.data.remote

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.*
import com.songguomusic.app.data.prefs.SettingsRepository
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class FaultStore : DataStore<Preferences> {
    val saved = MutableStateFlow<Preferences>(emptyPreferences())
    val readFailure = AtomicReference<Exception?>()
    val readFailed = CompletableDeferred<Unit>()
    var writeFailure: Exception? = null
    var writer: Job? = null
    override val data = flow {
        readFailure.getAndSet(null)?.let {
            readFailed.complete(Unit)
            throw it
        }
        emitAll(saved)
    }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
        writer = currentCoroutineContext().job
        val next = transform(saved.value)
        writeFailure?.let { writeFailure = null; throw it }
        saved.value = next
        return next
    }
}

internal class AccountStorageFixture {
    val errors = ConcurrentLinkedQueue<Throwable>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> errors.add(e) })
    val switches = FaultStore()
    val settings = SettingsRepository(switches)
    val auth = FaultStore()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    fun repository(store: DataStore<Preferences> = auth) = QishuiPlaybackAccountRepository(
        store, settings.qishuiDedicatedPlaybackAccountEnabled, settings::setQishuiDedicatedPlaybackAccountEnabled,
        { _, _ -> QishuiDedicatedSessionProfile("42") }, QishuiQrFixture(), AccountSessionCipher { key }, scope,
    )
}

internal fun storageTest(block: suspend AccountStorageFixture.() -> Unit) = runBlocking {
    val fixture = AccountStorageFixture()
    try {
        withTimeout(5000) { fixture.block() }
    } finally {
        fixture.scope.coroutineContext.job.cancelAndJoin()
        assertTrue(fixture.errors.toString(), fixture.errors.isEmpty())
    }
}

class QishuiAccountStorageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun startupReadFailureWhileDisabledRetainsEncryptedAccount() = storageTest {
        repository().importCookie("sessionid=test").getOrThrow()
        settings.setQishuiDedicatedPlaybackAccountEnabled(false)
        val original = auth.saved.value
        auth.readFailure.set(IOException())
        val restored = repository()
        auth.readFailed.await()
        assertNull(restored.activeSession())
        assertFalse(restored.isDedicatedPlaybackActive.value)
        assertEquals(original, auth.saved.value)
        settings.setQishuiDedicatedPlaybackAccountEnabled(true)
        assertEquals("42", restored.activeSession()?.profile?.userId)
        restored.session.filterNotNull().first()
        restored.isDedicatedPlaybackActive.first { it }
    }

    @Test fun directReadFailuresDoNotExpireCredentialsOrSwallowCancellation() = storageTest {
        val repo = repository()
        repo.importCookie("sessionid=test").getOrThrow()
        repo.session.filterNotNull().first()
        repo.isDedicatedPlaybackActive.first { it }
        val original = auth.saved.value
        auth.readFailure.set(IOException())
        assertNull(repo.activeSession())
        auth.readFailure.set(IOException())
        assertEquals(DedicatedRefreshOutcome.NOT_CONFIGURED, repo.refreshSessionAndVipOutcome())
        auth.readFailure.set(CancellationException())
        assertTrue(runCatching { repo.activeSession() }.exceptionOrNull() is CancellationException)
        assertEquals(original, auth.saved.value)
        assertEquals("42", repo.activeSession()?.profile?.userId)
    }

    @Test fun truncatedPreferencesAreReplacedAndAcceptANewBinding() = storageTest {
        val file = folder.newFile("auth.preferences_pb")
        file.writeBytes(byteArrayOf(10, 8, 1))
        val store = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { file.toOkioPath() },
            corruptionHandler = qishuiAuthCorruptionHandler,
            scope = scope,
        )
        val repo = repository(store)
        assertEquals(emptyPreferences(), store.data.first())
        assertNull(repo.activeSession())
        repo.importCookie("sessionid=test").getOrThrow()
        assertEquals("42", repo.activeSession()?.profile?.userId)
        assertTrue(store.data.first().asMap().isNotEmpty())
    }
}
