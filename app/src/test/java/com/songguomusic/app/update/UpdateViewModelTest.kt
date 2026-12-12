package com.songguomusic.app.update

import android.content.Intent
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateViewModelTest {
    // All continuations run inline on the test thread, including when a gate opens.
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val gateway = FakeGateway()
    private val viewModel = UpdateViewModel(gateway, scope)
    private val state get() = viewModel.state.value

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun notPublishedShowsLatestVersionWithoutFallback() {
        assertLatestVersion(UpdateCheckResult.NotPublished)
    }

    @Test
    fun upToDateShowsLatestVersionWithoutFallback() {
        assertLatestVersion(UpdateCheckResult.UpToDate)
    }

    private fun assertLatestVersion(result: UpdateCheckResult) {
        gateway.checkResult = { result }
        viewModel.check(manual = true, showDialog = true)
        assertEquals(UpdateUiState(hasCheckedOnce = true, dialogVisible = true, status = "当前已是最新版本"), state)
    }

    @Test
    fun manualPanelCheckDoesNotRequireADialog() {
        gateway.checkResult = { UpdateCheckResult.NotPublished }
        viewModel.check(manual = true)
        assertEquals(UpdateUiState(hasCheckedOnce = true, status = "当前已是最新版本"), state)
    }

    @Test
    fun cachedApkAndFullNotesAreRestoredUntilReleaseDisappears() {
        val notes = CompletableDeferred<String>()
        gateway.cached = File("cached.apk")
        gateway.notes = { version ->
            assertEquals("1.0.36-mod1", version)
            notes.await()
        }
        viewModel.check(manual = true)
        assertTrue(state.readyToInstall)
        assertTrue(state.loadingFullNotes)
        assertEquals("摘要", state.effectiveReleaseNotes)
        viewModel.openNotesDialog()
        assertTrue(state.notesDialogVisible)
        notes.complete("完整说明")
        assertEquals("完整说明", state.effectiveReleaseNotes)
        assertFalse(state.loadingFullNotes)
        assertEquals(0, gateway.downloads)
        assertLatestVersion(UpdateCheckResult.NotPublished)
        viewModel.install { throw AssertionError("Withdrawn APK reached installer") }
        assertEquals(0, gateway.preparations)
    }

    @Test
    fun recheckWithoutVerifiedApkDropsOldFileAndAllowsRedownload() {
        gateway.cached = File("cached.apk")
        viewModel.check(manual = true)
        assertTrue(state.readyToInstall)
        gateway.cached = null
        viewModel.check(manual = true)
        assertFalse(state.readyToInstall)
        viewModel.install { throw AssertionError("Stale APK reached installer") }
        assertEquals(0, gateway.preparations)
        viewModel.download()
        assertTrue(state.readyToInstall)
    }

    @Test
    fun notesFailureKeepsSummaryWithoutOfferingBackup() {
        gateway.notes = { throw UpdateNetworkException("offline") }
        viewModel.check(manual = true)
        assertEquals("摘要", state.effectiveReleaseNotes)
        assertFalse(state.loadingFullNotes)
        assertNull(state.backupReason)
        assertNull(state.error)
    }

    @Test
    fun manualCheckQueuedDuringAutomaticThrottleStillRuns() {
        val automatic = CompletableDeferred<UpdateCheckResult>()
        gateway.checkResult = { manual ->
            if (manual) UpdateCheckResult.UpToDate else automatic.await()
        }
        viewModel.check(manual = false)
        viewModel.check(manual = true)
        automatic.complete(UpdateCheckResult.Throttled)
        assertEquals(listOf(false, true), gateway.checks)
        assertEquals(UpdateUiState(hasCheckedOnce = true, status = "当前已是最新版本"), state)
    }

    @Test
    fun networkFailureOffersCheckFallback() {
        gateway.checkResult = { throw UpdateNetworkException("offline") }
        viewModel.check(manual = true)
        assertFalse(state.checking)
        assertEquals("GitHub 检查失败，可使用蓝奏云下载", state.error)
        assertEquals(UpdateFallbackReason.CHECK_UNAVAILABLE, state.backupReason)
    }

    @Test
    fun cancelledDownloadCannotRestoreProgressOrOverwriteRetry() {
        val finishOld = CompletableDeferred<Unit>()
        val finishRetry = CompletableDeferred<Unit>()
        lateinit var oldProgress: (Int) -> Unit
        lateinit var retryProgress: (Int) -> Unit
        gateway.transfer = { progress ->
            oldProgress = progress
            progress(30)
            // Simulate a blocking read which outlives cancellation and the start of a retry.
            withContext(NonCancellable) { finishOld.await() }
        }
        viewModel.check(manual = true)
        viewModel.download()
        assertEquals(30, state.progress)
        viewModel.cancelDownload()
        assertEquals(1, gateway.cancellations)
        oldProgress(95)
        assertNull(state.progress)
        assertNull(state.backupReason)
        assertEquals("下载已取消，可重新下载", state.error)

        gateway.transfer = { progress ->
            retryProgress = progress
            progress(10)
            finishRetry.await()
        }
        viewModel.download()
        assertEquals(2, gateway.downloads)
        oldProgress(99)
        assertEquals(10, state.progress)
        finishOld.complete(Unit)
        assertEquals(10, state.progress)
        assertFalse(state.readyToInstall)
        assertNull(state.error)
        finishRetry.complete(Unit)
        assertTrue(state.readyToInstall)
        retryProgress(100)
        assertNull(state.progress)
    }

    @Test
    fun repositoryCancellationClearsProgressAndAllowsRetry() {
        viewModel.check(manual = true)
        gateway.transfer = { throw CancellationException("cancelled by repository") }
        viewModel.download()
        assertNull(state.progress)
        assertNull(state.error)
        assertFalse(state.readyToInstall)
        gateway.transfer = {}
        viewModel.download()
        assertTrue(state.readyToInstall)
    }

    @Test
    fun missingFileClearsDownloadedReferenceAndAllowsImmediateDownload() {
        downloadUpdate()
        gateway.prepare = { throw FileNotFoundException() }
        viewModel.install { throw AssertionError("Missing APK reached installer") }
        assertInvalidated("网络或文件读取失败，请检查网络与剩余空间后重试")
        viewModel.install { throw AssertionError("Stale APK reached installer") }
        assertInvalidated("安装包已失效，请重新下载")
        assertEquals(1, gateway.preparations)
        viewModel.download()
        assertEquals(2, gateway.downloads)
        assertTrue(state.readyToInstall)
        assertNull(state.error)
    }

    @Test
    fun invalidDigestAllowsImmediateManualCheck() {
        downloadUpdate()
        gateway.prepare = { throw IllegalArgumentException("安装包校验失败，请重新下载") }
        viewModel.install { throw AssertionError("Corrupt APK reached installer") }
        assertInvalidated("安装包校验失败，请重新下载")
        viewModel.dismiss()
        assertLatestVersion(UpdateCheckResult.UpToDate)
    }

    @Test
    fun unavailableInstallerKeepsVerifiedFileForRetry() {
        downloadUpdate()
        val intent = Intent()
        gateway.prepare = { intent }
        viewModel.install { throw IllegalStateException("No installer") }
        assertEquals("无法打开系统安装程序，请稍后重试。", state.error)
        assertTrue(state.readyToInstall)
        assertFalse(state.preparingInstall)
        assertNull(state.backupReason)
        var launched: Intent? = null
        viewModel.install { launched = it }
        assertSame(intent, launched)
        assertEquals(1, gateway.downloads)
        assertEquals(2, gateway.preparations)
        assertTrue(state.readyToInstall)
        assertFalse(state.preparingInstall)
        assertNull(state.error)
    }

    private fun downloadUpdate() {
        viewModel.check(manual = true)
        viewModel.download()
        assertTrue(state.readyToInstall)
    }

    private fun assertInvalidated(message: String) {
        assertFalse(state.readyToInstall)
        assertFalse(state.preparingInstall)
        assertNull(state.backupReason)
        assertEquals(message, state.error)
    }

    private class FakeGateway : UpdateGateway {
        private val available = UpdateCheckResult.Available(
            UpdateManifest(
                schemaVersion = 1,
                versionCode = 41,
                versionName = "1.0.36-mod1",
                minSdk = 26,
                packageName = "com.songguomusic.app.mod",
                apkUrl = "$RELEASES_URL/download/v1.0.36-mod1/SONG-v1.0.36-mod1.apk",
                sizeBytes = 1024,
                sha256 = "a".repeat(64),
                signingCertificateSha256 = RELEASE_CERTIFICATE_SHA256,
                releaseNotes = "摘要",
            ),
            installBlockReason = null,
        )
        val checks = mutableListOf<Boolean>()
        var checkResult: suspend (Boolean) -> UpdateCheckResult = { available }
        var cached: File? = null
        var notes: suspend (String) -> String? = { null }
        var transfer: suspend ((Int) -> Unit) -> Unit = {}
        var prepare: () -> Intent = { throw AssertionError("Unexpected install") }
        var downloads = 0
        var cancellations = 0
        var preparations = 0

        override suspend fun check(manual: Boolean): UpdateCheckResult {
            checks += manual
            return checkResult(manual)
        }

        override suspend fun verifiedDownloadOrNull(release: UpdateManifest): File? = cached

        override suspend fun fetchReleaseNotesBody(versionName: String): String? = notes(versionName)

        override suspend fun download(release: UpdateManifest, onProgress: (Int) -> Unit): File {
            downloads++
            transfer(onProgress)
            return File("SONG-${release.versionCode}.apk")
        }

        override fun cancelDownload() {
            cancellations++
        }

        override suspend fun installIntent(file: File, release: UpdateManifest): Intent {
            preparations++
            return prepare()
        }
    }
}
