package com.songguomusic.app.update

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import java.io.IOException
import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class UpdateFallbackReason {
    CHECK_UNAVAILABLE,
    NOT_PUBLISHED,
    DOWNLOAD_UNAVAILABLE,
}

/** Only transport failures belong here; validation and local file failures stay distinct. */
internal class UpdateNetworkException(message: String, cause: IOException? = null) :
    IOException(message, cause)

/** A browser download is offered only for explicitly classified GitHub availability failures. */
internal object UpdateFallbackPolicy {
    fun checkFailure(error: Exception): UpdateFallbackReason? =
        if (error is UpdateNetworkException) UpdateFallbackReason.CHECK_UNAVAILABLE else null

    fun checkResult(result: UpdateCheckResult): UpdateFallbackReason? =
        if (result == UpdateCheckResult.NotPublished) UpdateFallbackReason.NOT_PUBLISHED else null

    fun downloadFailure(error: Exception): UpdateFallbackReason? =
        if (error is UpdateNetworkException) UpdateFallbackReason.DOWNLOAD_UNAVAILABLE else null
}

/** A verified, public folder share. This is a browser fallback, never an APK download URL. */
internal const val UPDATE_BACKUP_SHARE_URL = "https://wwbaj.lanzouw.com/b01jtmjx0f"
// This is a public folder extraction code, not a cloud-account password or API credential.
internal const val UPDATE_BACKUP_EXTRACTION_CODE = "ljhzcm999"
internal const val UPDATE_BACKUP_SHARE_TEXT = "$UPDATE_BACKUP_SHARE_URL\n提取码：$UPDATE_BACKUP_EXTRACTION_CODE"
@Deprecated("Removed by ui-dev in T003 Step 3")
internal const val UPDATE_QUARK_SHARE_URL = ""

internal object UpdateBackupPolicy {
    fun isOfficialShareUrl(value: String): Boolean =
        value == "https://wwbaj.lanzouw.com/b01jtmjx0f"

    fun open(openExternal: (String) -> Unit, copyLink: (String) -> Unit): BackupActionResult =
        openWithExtractionCode(openExternal, copyLink, copyExtractionCode = null).result

    fun openWithExtractionCode(
        openExternal: (String) -> Unit,
        copyLink: (String) -> Unit,
        copyExtractionCode: ((String) -> Unit)? = null,
    ): BackupOpenOutcome {
        check(isOfficialShareUrl(UPDATE_BACKUP_SHARE_URL))
        val codeCopied = copyExtractionCode != null &&
            runCatching { copyExtractionCode(UPDATE_BACKUP_EXTRACTION_CODE) }.isSuccess
        return try {
            openExternal(UPDATE_BACKUP_SHARE_URL)
            BackupOpenOutcome(BackupActionResult.OPENED, extractionCodeCopied = codeCopied)
        } catch (_: Exception) {
            val result = copy(copyLink)
            BackupOpenOutcome(result, extractionCodeCopied = result == BackupActionResult.COPIED)
        }
    }

    fun copy(copyLink: (String) -> Unit): BackupActionResult {
        check(isOfficialShareUrl(UPDATE_BACKUP_SHARE_URL))
        return try {
            copyLink(UPDATE_BACKUP_SHARE_TEXT)
            BackupActionResult.COPIED
        } catch (_: Exception) {
            BackupActionResult.UNAVAILABLE
        }
    }

    @Deprecated("Removed by ui-dev in T003 Step 3")
    fun openQuark(openExternal: (String) -> Unit, copyLink: (String) -> Unit): BackupActionResult =
        BackupActionResult.UNAVAILABLE
}

internal enum class BackupActionResult { OPENED, COPIED, UNAVAILABLE }

internal data class BackupOpenOutcome(
    val result: BackupActionResult,
    val extractionCodeCopied: Boolean = false,
)

internal const val RELEASES_URL = "https://github.com/zcm6/songguo-mod/releases"
internal const val UPDATE_MANIFEST_URL = "$RELEASES_URL/latest/download/update-songguomusic.json"
internal const val RELEASE_CERTIFICATE_SHA256 = "f7a8c42013ba1842c62be99b605bc409aaaecd1d57c79608e8ef7822d49dcb29"
internal const val MAX_APK_BYTES = 200L * 1024 * 1024
internal const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

@Serializable
data class UpdateManifest(
    val schemaVersion: Int,
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val packageName: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val signingCertificateSha256: String,
    val releaseNotes: String,
) {
    val releaseUrl: String get() = "$RELEASES_URL/tag/v$versionName"
}

internal object UpdatePolicy {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): UpdateManifest {
        require(text.length <= 64 * 1024) { "更新说明过大" }
        val manifest = json.decodeFromString<UpdateManifest>(text)
        require(manifest.schemaVersion == 1) { "暂不支持此更新格式" }
        require(manifest.packageName == BuildConfig.APPLICATION_ID) { "安装包不属于当前松果SONG应用" }
        require(manifest.versionCode > 0 && manifest.minSdk >= 26) { "更新版本信息无效" }
        val version = manifest.versionName
        require(version.length <= 32 &&
            version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*)?"))) {
            "更新版本号无效"
        }
        require(manifest.sizeBytes in 1..MAX_APK_BYTES) { "安装包大小无效" }
        require(manifest.sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "缺少安装包校验信息" }
        require(manifest.signingCertificateSha256.equals(RELEASE_CERTIFICATE_SHA256, true)) { "更新签名信息不匹配" }
        val url = URI(manifest.apkUrl)
        val directory = "/zcm6/songguo-mod/releases/download/v$version"
        require(url.scheme == "https" && url.host == "github.com" && url.rawAuthority == "github.com" && url.port == -1 &&
            url.userInfo == null && url.query == null && url.fragment == null &&
            (url.rawPath == "$directory/SONG-v$version.apk" || url.rawPath == "$directory/songguo-mod-v$version.apk")) {
            "更新下载地址不属于专属版发布仓库"
        }
        require(manifest.releaseNotes.length <= 12_000) { "更新说明过大" }
        return manifest
    }

    fun shouldCheckAutomatically(nowMs: Long, lastAttemptMs: Long): Boolean =
        lastAttemptMs <= 0 || nowMs < lastAttemptMs || nowMs - lastAttemptMs >= AUTO_CHECK_INTERVAL_MS

    fun isNewer(remoteCode: Long, installedCode: Long): Boolean = remoteCode > installedCode

    fun verifyIdentity(
        manifest: UpdateManifest,
        actualPackage: String,
        actualCode: Long,
        actualSigners: Set<String>,
        installedSigners: Set<String>,
    ) {
        require(actualPackage == BuildConfig.APPLICATION_ID &&
            actualPackage == manifest.packageName && actualCode == manifest.versionCode) {
            "安装包版本或包名与发布信息不一致"
        }
        val signers = actualSigners.map { it.lowercase() }.toSet()
        require(signers == setOf(RELEASE_CERTIFICATE_SHA256)) { "安装包不是正式签名版本" }
        require(signers == installedSigners.map { it.lowercase() }.toSet()) {
            "当前安装的是不同签名版本，无法覆盖更新。请勿卸载，以免丢失数据。"
        }
    }
}

/** Shared flat update action: no elevation, ripple, or pressed scrim. */
@Composable
internal fun UpdateActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color,
    borderColor: Color,
    contentColor: Color,
    enabled: Boolean = true,
    visualEnabled: Boolean = enabled,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val motion = LocalSongMotion.current
    val flatDetail = LocalSettingsDetailStyle.current
    val container by animateColorAsState(
        if (flatDetail) contentColor.copy(alpha = if (enabled && pressed) .08f else .045f) else containerColor,
        motion.fade(), label = "actionContainer",
    )
    val border by animateColorAsState(
        if (flatDetail) contentColor.copy(alpha = .09f) else borderColor,
        motion.fade(), label = "actionBorder",
    )
    val indication = rememberGlassIconIndication(GlassPressKind.Capsule)
    val shape = RoundedCornerShape(14.dp)
    val showFocus = enabled && focused
    val labelColor = if (visualEnabled) contentColor else contentColor.copy(alpha = contentColor.alpha * 0.38f)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .then(if (!flatDetail && LocalLiquidGlassMaterialMode.current != null) Modifier.clearLiquidGlass(shape) else Modifier)
            // Detail actions share a flat tint; other surfaces retain the caller's glass tint.
            .background(if (visualEnabled) container else container.copy(alpha = container.alpha * 0.5f))
            .border(
                width = if (showFocus) 2.dp else 1.dp,
                color = when {
                    showFocus -> contentColor.copy(alpha = 0.65f)
                    visualEnabled -> border
                    else -> border.copy(alpha = border.alpha * 0.5f)
                },
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = if (flatDetail) null else indication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = labelColor)
    }
}
