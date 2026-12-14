package com.songguomusic.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import com.songguomusic.app.data.model.QishuiPlaybackSession
import java.util.UUID
import org.json.JSONObject

/** Encrypted samples stay inside the normal Media3 -> platform crypto -> audio codec path. */
@UnstableApi
internal fun authorizedQishuiMediaSource(
    item: MediaItem,
    upstream: DataSource.Factory,
    grant: QishuiPlaybackSession,
): MediaSource {
    val uri = item.localConfiguration?.uri ?: Uri.EMPTY
    val url = item.localConfiguration?.uri?.toString()
    val callback = object : MediaDrmCallback {
        override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): MediaDrmCallback.Response {
            throw MediaDrmCallbackException(
                DataSpec(uri),
                uri,
                emptyMap(),
                0L,
                IllegalStateException("ClearKey provisioning is unsupported for Qishui sessions"),
            )
        }

        override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): MediaDrmCallback.Response {
            val kid = if (uuid == C.CLEARKEY_UUID && request.data.size <= 2048) runCatching {
                val payload = JSONObject(String(request.data, Charsets.UTF_8))
                val ids = payload.getJSONArray("kids")
                if (ids.length() == 1 && payload.optString("type", "temporary") == "temporary")
                    ids.getString(0).trimEnd('=').replace('+', '-').replace('/', '_') else null
            }.getOrNull() else null
            val response = kid?.let { grant.respond(item.mediaId, url, it) }
                ?: throw MediaDrmCallbackException(
                    DataSpec(uri),
                    uri,
                    emptyMap(),
                    0L,
                    IllegalStateException("Qishui playback session expired or key request mismatch"),
                )
            return MediaDrmCallback.Response(response)
        }
    }
    val manager = DefaultDrmSessionManager.Builder()
        .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
        .setSessionKeepaliveMs(30_000L)
        .build(callback)
    val extractors = ExtractorsFactory { arrayOf(AuthorizedAacExtractor()) }
    return ProgressiveMediaSource.Factory(upstream, extractors)
        .setDrmSessionManagerProvider { manager }
        .setLoadErrorHandlingPolicy(SongLoadErrorHandlingPolicy())
        .createMediaSource(item)
}
