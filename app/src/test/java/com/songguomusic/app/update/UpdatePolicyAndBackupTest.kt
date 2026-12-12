package com.songguomusic.app.update

import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyAndBackupTest {
    private val releases = "https://github.com/zcm6/songguo-mod/releases"
    private val certificate = "f7a8c42013ba1842c62be99b605bc409aaaecd1d57c79608e8ef7822d49dcb29"
    private val upstreamCertificate =
        "48:F8:72:31:FB:0D:A0:DB:F6:77:5A:AA:07:24:21:BC:ED:99:67:C9:1C:93:C4:11:88:D7:CB:E8:2B:93:05:F8"
            .replace(":", "").lowercase()
    private val share = "https://wwbaj.lanzouw.com/b01jtmjx0f"
    private val shareText = "$share\n提取码：ljhzcm999"

    private fun manifest(version: String = "1.0.28-mod3", prefix: String = "SONG") = UpdateManifest(
        schemaVersion = 1,
        versionCode = 35,
        versionName = version,
        minSdk = 26,
        packageName = "com.songguomusic.app.mod",
        apkUrl = "$releases/download/v$version/$prefix-v$version.apk",
        sizeBytes = 12345678L,
        sha256 = "aB09".repeat(16),
        signingCertificateSha256 = certificate,
        releaseNotes = "更新说明",
    )

    private fun parse(value: UpdateManifest) =
        UpdatePolicy.parse(Json.encodeToString(UpdateManifest.serializer(), value))

    private fun reject(value: UpdateManifest) {
        assertThrows(IllegalArgumentException::class.java) { parse(value) }
    }

    @Test
    fun acceptsBothReleaseFilenamesAndVersionFormats() {
        assertEquals("$releases/latest/download/update-songguomusic.json", UPDATE_MANIFEST_URL)
        listOf(
            manifest(), manifest(prefix = "songguo-mod"), manifest("1.0.29"),
            manifest("1.0.29-rc.2"), manifest("1.0.0-" + "a".repeat(26)),
        ).forEach {
            val parsed = parse(it)
            assertEquals(it, parsed)
            assertEquals("$releases/tag/v${it.versionName}", parsed.releaseUrl)
        }
    }

    @Test
    fun rejectsInvalidVersionsEvenWithMatchingTagAndFilename() {
        listOf("1.0", "1.0.28-", "1.0.28-a..b", "1.0.28-rc/1", "1.0.28+1", "1.0.0-" + "a".repeat(27))
            .forEach { reject(manifest(it)) }
    }

    @Test
    fun rejectsOtherRepositoriesAndNonCanonicalAssetUrls() {
        val release = manifest()
        val url = release.apkUrl
        listOf(
            url.replace("zcm6/songguo-mod", "upstream/Songguo-SONG"),
            url.replace("zcm6", "other"),
            url.replace("https:", "http:"),
            url.replace("github.com", "github.com.example.org"),
            url.replace("github.com", "user@github.com"),
            url.replace("github.com", "github.com:443"),
            url.replace("github.com", "github.com:"),
            url.replace("/download/", "/other/../download/"),
            url.replace("SONG-v", "%53ONG-v"),
            url.replaceFirst("mod3/", "mod2/"),
            url.replace("mod3.apk", "mod4.apk"),
            url.replace("SONG-v", "other-v"),
            "$url?download=1", "$url#fragment",
        ).forEach { reject(release.copy(apkUrl = it)) }
    }

    @Test
    fun rejectsWrongApplicationSignerOrHash() {
        val release = manifest()
        reject(release.copy(packageName = "com.songguomusic.app"))
        reject(release.copy(signingCertificateSha256 = upstreamCertificate))
        reject(release.copy(sha256 = "a".repeat(63)))
        reject(release.copy(sha256 = "z".repeat(64)))
        reject(release.copy(sha256 = "b".repeat(65)))
    }

    @Test
    fun enforcesSizeAndNotesLimits() {
        val release = manifest()
        val limit = release.copy(sizeBytes = 200L * 1024 * 1024, releaseNotes = "a".repeat(12_000))
        assertEquals(limit, parse(limit))
        reject(release.copy(sizeBytes = 0))
        reject(release.copy(sizeBytes = -1))
        reject(release.copy(sizeBytes = limit.sizeBytes + 1))
        reject(release.copy(releaseNotes = limit.releaseNotes + "a"))
    }

    @Test
    fun requiresMatchingPackageCodeAndExactlyOneReleaseSignerOnBothSides() {
        val release = manifest()
        fun verify(
            pkg: String = release.packageName,
            code: Long = release.versionCode,
            apk: Set<String> = setOf(certificate),
            installed: Set<String> = setOf(certificate),
        ) = UpdatePolicy.verifyIdentity(release, pkg, code, apk, installed)

        verify()
        verify(apk = setOf(certificate.take(16).uppercase() + certificate.drop(16)),
            installed = setOf(certificate.uppercase()))
        val debug = "d".repeat(64)
        listOf(emptySet(), setOf(debug), setOf(upstreamCertificate), setOf(certificate, debug)).forEach {
            assertThrows(IllegalArgumentException::class.java) { verify(apk = it) }
            assertThrows(IllegalArgumentException::class.java) { verify(installed = it) }
            assertThrows(IllegalArgumentException::class.java) { verify(apk = it, installed = it) }
        }
        assertThrows(IllegalArgumentException::class.java) { verify(pkg = "com.songguomusic.app") }
        assertThrows(IllegalArgumentException::class.java) { verify(code = release.versionCode + 1) }
    }

    @Test
    fun onlyHigherVersionCodesAreUpdates() {
        assertTrue(UpdatePolicy.isNewer(35, 34))
        assertFalse(UpdatePolicy.isNewer(35, 35))
        assertFalse(UpdatePolicy.isNewer(34, 35))
    }

    @Test
    fun checksOnFirstAttemptClockRollbackOrAfterOneDay() {
        val day = 24L * 60 * 60 * 1000
        assertTrue(UpdatePolicy.shouldCheckAutomatically(1, 0))
        assertTrue(UpdatePolicy.shouldCheckAutomatically(1, 2))
        assertFalse(UpdatePolicy.shouldCheckAutomatically(day, 1))
        assertTrue(UpdatePolicy.shouldCheckAutomatically(day + 1, 1))
    }

    @Test
    fun acceptsOnlyTheExactBackupShare() {
        assertTrue(UpdateBackupPolicy.isOfficialShareUrl(share))
        listOf(
            "https://other.lanzouq.com/b01giao5fg",
            "https://pan.example.org/s/e03f1f108636",
            share.replace("https:", "http:"),
            share.replace("wwbaj", "user@wwbaj"),
            share.replace(".com/", ".com:443/"),
            share.replace("b01jtmjx0f", "different"),
            "$share/", "$share?x=1", "$share#fragment",
        ).forEach { assertFalse(it, UpdateBackupPolicy.isOfficialShareUrl(it)) }
    }

    @Test
    fun copiesCodeBeforeOpeningBrowser() {
        val calls = mutableListOf<String>()
        val outcome = UpdateBackupPolicy.openWithExtractionCode(
            openExternal = { calls.add(it) },
            copyLink = { calls.add(it) },
            copyExtractionCode = { calls.add(it) },
        )
        assertEquals(listOf("ljhzcm999", share), calls)
        assertEquals(BackupOpenOutcome(BackupActionResult.OPENED, true), outcome)
    }

    @Test
    fun clipboardFailureDoesNotBlockBrowserOrReportACopy() {
        var opened: String? = null
        val outcome = UpdateBackupPolicy.openWithExtractionCode(
            openExternal = { opened = it },
            copyLink = { error("Unexpected fallback") },
            copyExtractionCode = { throw SecurityException() },
        )
        assertEquals(share, opened)
        assertEquals(BackupOpenOutcome(BackupActionResult.OPENED, false), outcome)
    }

    @Test
    fun browserFailureCopiesFullTextEvenIfCodeCopyFailed() {
        var copied: String? = null
        val outcome = UpdateBackupPolicy.openWithExtractionCode(
            openExternal = { error("No browser") },
            copyLink = { copied = it },
            copyExtractionCode = { throw SecurityException() },
        )
        assertEquals(shareText, copied)
        assertEquals(BackupOpenOutcome(BackupActionResult.COPIED, true), outcome)
    }

    @Test
    fun failedBrowserAndFallbackCopyReturnUnavailable() {
        val outcome = UpdateBackupPolicy.openWithExtractionCode(
            openExternal = { error("No browser") },
            copyLink = { throw SecurityException() },
            copyExtractionCode = { throw SecurityException() },
        )
        assertEquals(BackupOpenOutcome(BackupActionResult.UNAVAILABLE, false), outcome)
    }

    @Test
    fun legacyOpenStillCopiesFullTextOnBrowserFailure() {
        var copied: String? = null
        val result = UpdateBackupPolicy.open({ error("No browser") }, { copied = it })
        assertEquals(BackupActionResult.COPIED, result)
        assertEquals(shareText, copied)
    }

    @Test
    fun onlyTransportAndMissingManifestOfferFallback() {
        val network = UpdateNetworkException("offline")
        assertEquals(UpdateFallbackReason.CHECK_UNAVAILABLE, UpdateFallbackPolicy.checkFailure(network))
        assertEquals(UpdateFallbackReason.DOWNLOAD_UNAVAILABLE, UpdateFallbackPolicy.downloadFailure(network))
        assertEquals(UpdateFallbackReason.NOT_PUBLISHED, UpdateFallbackPolicy.checkResult(UpdateCheckResult.NotPublished))
        assertNull(UpdateFallbackPolicy.checkResult(UpdateCheckResult.Throttled))
        assertNull(UpdateFallbackPolicy.checkResult(UpdateCheckResult.UpToDate))
        assertNull(UpdateFallbackPolicy.checkResult(UpdateCheckResult.Available(manifest(), null)))
        listOf(
            IllegalArgumentException("signature"), IllegalStateException("hash"),
            SecurityException(), SSLHandshakeException("TLS"), IOException("disk"),
        ).forEach {
            assertNull(UpdateFallbackPolicy.checkFailure(it))
            assertNull(UpdateFallbackPolicy.downloadFailure(it))
        }
    }
}
