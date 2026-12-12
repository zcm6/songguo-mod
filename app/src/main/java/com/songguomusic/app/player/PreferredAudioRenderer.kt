package com.songguomusic.app.player

import android.content.Context
import android.os.Build
import android.os.Handler
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException
import com.songguomusic.app.data.prefs.AudioDecoderPreference

private const val DECODER_LOG_TAG = "SongguoAudioDecoder"
private const val HIGH_PRECISION_CLOCK_INTERVAL_US = 10_000L
private const val LYRICS_PRECISION_CLOCK_INTERVAL_US = 50_000L

internal enum class AudioDecoderKind(val label: String) {
    HARDWARE_OFFLOAD("硬件直通 (DSP)"),
    HARDWARE("硬件解码"),
    SOFTWARE("软件解码"),
    UNKNOWN("类型未确认"),
}

internal data class ActiveAudioDecoder(
    val name: String,
    val kind: AudioDecoderKind,
    val mimeType: String? = null,
    val inProcessSoftware: Boolean = isInProcessSoftwareDecoder(name),
) {
    val displayKindLabel: String
        get() = when {
            kind == AudioDecoderKind.SOFTWARE && inProcessSoftware -> "进程内软解"
            else -> kind.label
        }

    val formatLabel: String?
        get() = audioDecoderFormatLabel(mimeType)
}

internal fun audioDecoderFormatLabel(mimeType: String?): String? {
    val raw = mimeType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when (raw) {
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_ALAC -> "ALAC"
        MimeTypes.AUDIO_WAV, MimeTypes.AUDIO_RAW -> "PCM"
        MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby"
        else -> raw.substringAfter('/', missingDelimiterValue = raw).uppercase()
    }
}

internal fun formatAudioDecoderStatus(
    selectedMode: AudioDecoderPreference,
    active: ActiveAudioDecoder?,
    isPlaying: Boolean,
): String {
    if (active != null) {
        val runtimeState = if (isPlaying) "使用中" else "已暂停"
        val formatPart = active.formatLabel?.let { " · $it" }.orEmpty()
        val fallbackNote = if (selectedMode == AudioDecoderPreference.HARDWARE &&
            active.kind == AudioDecoderKind.SOFTWARE
        ) {
            "（已回退）"
        } else {
            ""
        }
        return "$runtimeState · ${active.displayKindLabel}$formatPart\n${active.name}$fallbackNote"
    }
    return "待播放"
}

internal fun isInProcessSoftwareDecoder(name: String): Boolean =
    name.contains(".inproc.", ignoreCase = true)

internal fun shouldUseAudioOffload(
    preference: AudioDecoderPreference,
    sdk: Int = Build.VERSION.SDK_INT,
    visualObserverActive: Boolean = false,
    smartMixActive: Boolean = false,
    overlapActive: Boolean = false,
    offloadBlockedForItem: Boolean = false,
): Boolean = (preference == AudioDecoderPreference.SYSTEM || preference == AudioDecoderPreference.HARDWARE) &&
    sdk >= 29 && !visualObserverActive && !smartMixActive && !overlapActive && !offloadBlockedForItem

/** Returning from the visualizer or completing a blend must not reopen live PCM output. */
internal fun deferAudioOffloadEnable(
    enabling: Boolean, explicitChoice: Boolean, playWhenReady: Boolean, state: Int,
): Boolean = enabling && !explicitChoice && playWhenReady &&
    (state == Player.STATE_READY || state == Player.STATE_BUFFERING)

/** Per-deck, main-thread counters. Keep no exceptions, media, device names or account data. */
@UnstableApi
internal class DeckOutputDiagnostics : AnalyticsListener {
    private var initialized = 0
    private var released = 0
    private var lastOffload: Boolean? = null
    private var underruns = 0
    private var sinkErrors = 0

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        initialized++
        lastOffload = audioTrackConfig.offload
    }

    override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        released++
    }

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
        underruns++
    }

    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
        sinkErrors++
    }

    fun describe(): String = "tracksCreated=$initialized tracksReleased=$released lastTrackOffload=$lastOffload " +
        "underruns=$underruns sinkErrors=$sinkErrors"
}

@UnstableApi
internal fun buildAudioOffloadPreferences(useOffload: Boolean): TrackSelectionParameters.AudioOffloadPreferences =
    TrackSelectionParameters.AudioOffloadPreferences.Builder()
        .setAudioOffloadMode(
            if (useOffload) TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
            else TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
        )
        .setIsGaplessSupportRequired(false)
        .setIsSpeedChangeSupportRequired(false)
        .build()

internal fun audioDecoderKind(name: String, sdk: Int, hardware: Boolean, software: Boolean): AudioDecoderKind {
    if (sdk >= 29) return when {
        // Some vendor components with an explicit .sw. marker advertise hardware acceleration.
        // Conflicting signals cannot establish a type. Keep the codec available for fallback.
        hardware && !software && !name.contains(".sw.", ignoreCase = true) -> AudioDecoderKind.HARDWARE
        software && !hardware && !name.contains(".hw.", ignoreCase = true) -> AudioDecoderKind.SOFTWARE
        else -> AudioDecoderKind.UNKNOWN
    }
    // Before API 29 Android has no hardware flag. Media3 marks ALL legacy audio codecs as software.
    return when {
        name.startsWith("OMX.google.", ignoreCase = true) || name.startsWith("OMX.ffmpeg.", ignoreCase = true) ||
            name.startsWith("c2.android.", ignoreCase = true) || name.startsWith("c2.google.", ignoreCase = true) -> AudioDecoderKind.SOFTWARE
        else -> AudioDecoderKind.UNKNOWN
    }
}

internal fun <T> prioritizeAudioDecoders(
    candidates: List<T>,
    preference: AudioDecoderPreference,
    sdk: Int,
    kind: (T) -> AudioDecoderKind,
    nameOf: (T) -> String = { "" },
): List<T> {
    if (candidates.size < 2) return candidates
    fun promoteInProcess(items: List<T>): List<T> {
        if (items.size < 2) return items
        val (inProc, external) = items.partition {
            kind(it) == AudioDecoderKind.SOFTWARE && isInProcessSoftwareDecoder(nameOf(it))
        }
        return if (inProc.isEmpty() || external.isEmpty()) items else inProc + external
    }
    if (preference == AudioDecoderPreference.SYSTEM) return promoteInProcess(candidates)
    val preferred = when (preference) {
        AudioDecoderPreference.SYSTEM -> return candidates
        // On Android 8–9 any actual hardware decoder is in the unclassified group.
        AudioDecoderPreference.HARDWARE -> if (sdk < 29) AudioDecoderKind.UNKNOWN else AudioDecoderKind.HARDWARE
        AudioDecoderPreference.SOFTWARE -> AudioDecoderKind.SOFTWARE
    }
    val (first, remaining) = candidates.partition { kind(it) == preferred }
    val orderedFirst = if (preference == AudioDecoderPreference.SOFTWARE) promoteInProcess(first) else first
    val orderedRemaining = if (preference == AudioDecoderPreference.HARDWARE) promoteInProcess(remaining) else remaining
    if (orderedFirst.isEmpty()) {
        return if (orderedRemaining === remaining) candidates else orderedRemaining
    }
    if (orderedRemaining.isEmpty()) {
        return if (orderedFirst === first) candidates else orderedFirst
    }
    return orderedFirst + orderedRemaining
}

@UnstableApi
private fun MediaCodecInfo.kind() = audioDecoderKind(name, Build.VERSION.SDK_INT, hardwareAccelerated, softwareOnly)

/** Media3 owns format/DRM checks, decoder fallback, buffering, the audio clock and PCM output. */
@UnstableApi
internal class PreferredAudioRenderer(
    context: Context,
    adapterFactory: MediaCodecAdapter.Factory,
    private val platformSelector: MediaCodecSelector,
    eventHandler: Handler,
    events: AudioRendererEventListener,
    sink: AudioSink,
    private val preference: () -> AudioDecoderPreference,
    private val highPrecisionClockActive: () -> Boolean = { false },
    private val lyricsPrecisionClockActive: () -> Boolean = { false },
    private val reportActive: (ActiveAudioDecoder?) -> Unit,
) : MediaCodecAudioRenderer(context, adapterFactory, platformSelector, true, eventHandler, events, sink) {
    companion object {
        internal const val MSG_REAPPLY_DECODER = 0x534F4E47
    }

    val outputDiagnostics = DeckOutputDiagnostics()
    var offloadDeferred = false

    private var appliedPreference = AudioDecoderPreference.SYSTEM
    private var requiresSecure = false
    private var lastInputFormat: Format? = null
    private var reportedBypassKey: String? = null
    private var forceReleaseOnNextFlush = false

    @Volatile
    var currentActiveDecoder: ActiveAudioDecoder? = null
        private set

    private fun publishActive(decoder: ActiveAudioDecoder?) {
        if (currentActiveDecoder == decoder) return
        currentActiveDecoder = decoder
        reportActive(decoder)
    }

    private var lastSyncedBypass: Boolean = false
    private var lastSyncedCodecInfo: MediaCodecInfo? = null
    private var lastSyncedFormat: Format? = null
    private var hasSyncedState: Boolean = false

    private fun syncActiveFromCodecOrBypass(formatHint: Format? = lastInputFormat) {
        val bypass = isBypassEnabled
        val currentInfo = if (bypass) null else codecInfo
        if (hasSyncedState && currentActiveDecoder != null &&
            lastSyncedBypass == bypass && lastSyncedCodecInfo === currentInfo && lastSyncedFormat === formatHint
        ) {
            return
        }
        if (bypass) {
            val fmt = formatHint ?: lastInputFormat
            val sampleMime = fmt?.sampleMimeType ?: return
            if (sampleMime == MimeTypes.AUDIO_RAW) {
                val resolvedMime = fmt.containerMimeType ?: MimeTypes.AUDIO_RAW
                val key = "raw:$resolvedMime"
                if (reportedBypassKey != key || currentActiveDecoder == null) {
                    reportedBypassKey = key
                    appliedPreference = preference()
                    publishActive(
                        ActiveAudioDecoder(
                            name = "Media3 内置解码",
                            kind = AudioDecoderKind.SOFTWARE,
                            mimeType = resolvedMime,
                            inProcessSoftware = true,
                        ),
                    )
                }
            } else {
                val key = "offload:$sampleMime"
                if (reportedBypassKey != key || currentActiveDecoder == null) {
                    reportedBypassKey = key
                    appliedPreference = preference()
                    runCatching {
                        Log.i(
                            DECODER_LOG_TAG,
                            "event=offload name=AudioDSP mime=$sampleMime pref=${appliedPreference.storedValue}",
                        )
                    }
                    publishActive(
                        ActiveAudioDecoder(
                            name = "AudioDSP ($sampleMime)",
                            kind = AudioDecoderKind.HARDWARE_OFFLOAD,
                            mimeType = sampleMime,
                            inProcessSoftware = false,
                        ),
                    )
                }
            }
            hasSyncedState = true
            lastSyncedBypass = true
            lastSyncedCodecInfo = null
            lastSyncedFormat = formatHint
            return
        }
        if (reportedBypassKey != null) {
            reportedBypassKey = null
        }
        val info = currentInfo ?: return
        val mime = formatHint?.sampleMimeType ?: info.mimeType
        val desired = if (mime == MimeTypes.AUDIO_RAW) {
            ActiveAudioDecoder(
                name = "Media3 内置解码",
                kind = AudioDecoderKind.SOFTWARE,
                mimeType = formatHint?.containerMimeType ?: MimeTypes.AUDIO_RAW,
                inProcessSoftware = true,
            )
        } else {
            ActiveAudioDecoder(
                name = info.name,
                kind = info.kind(),
                mimeType = mime,
                inProcessSoftware = isInProcessSoftwareDecoder(info.name),
            )
        }
        publishActive(desired)
        hasSyncedState = true
        lastSyncedBypass = false
        lastSyncedCodecInfo = info
        lastSyncedFormat = formatHint
    }

    private fun candidates(selector: MediaCodecSelector, format: Format, secure: Boolean, mode: AudioDecoderPreference): List<MediaCodecInfo> {
        val ordered = MediaCodecSelector { mime, requireSecure, requireTunneling ->
            val available = selector.getDecoderInfos(mime, requireSecure, requireTunneling)
            prioritizeAudioDecoders(available, mode, Build.VERSION.SDK_INT, { it.kind() }, { it.name })
        }
        // Media3 ranks format support after our stable ordering, so it can override an unsuitable preference.
        return super.getDecoderInfos(ordered, format, secure)
    }

    override fun getDecoderInfos(mediaCodecSelector: MediaCodecSelector, format: Format, requiresSecureDecoder: Boolean): List<MediaCodecInfo> {
        appliedPreference = preference()
        requiresSecure = requiresSecureDecoder
        return candidates(mediaCodecSelector, format, requiresSecureDecoder, appliedPreference)
    }

    override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
        val incoming = formatHolder.format
        lastInputFormat = incoming
        reportedBypassKey = null
        val evaluation = super.onInputFormatChanged(formatHolder)
        // Media3 keeps codecs alive across onDisabled() and reuses them on subsequent setMediaItem()
        // track switches without calling onCodecInitialized() again. Re-sync immediately here.
        syncActiveFromCodecOrBypass(incoming)
        return evaluation
    }

    override fun onOutputFormatChanged(format: Format, mediaFormat: android.media.MediaFormat?) {
        super.onOutputFormatChanged(format, mediaFormat)
        syncActiveFromCodecOrBypass(lastInputFormat ?: format)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        super.render(positionUs, elapsedRealtimeUs)
        syncActiveFromCodecOrBypass()
    }

    override fun shouldReleaseCodecInsteadOfFlushing(): Boolean {
        if (forceReleaseOnNextFlush) {
            forceReleaseOnNextFlush = false
            return true
        }
        val requested = preference()
        if (requested != appliedPreference) {
            val active = codecInfo
            val format = codecInputFormat ?: lastInputFormat
            if (active != null && format != null) {
                val first = try {
                    candidates(platformSelector, format, requiresSecure, requested).firstOrNull()
                } catch (_: DecoderQueryException) {
                    null
                }
                if (first != null && first.name != active.name) {
                    appliedPreference = requested
                    return true
                }
            }
        }
        return super.shouldReleaseCodecInsteadOfFlushing()
    }

    override fun handleMessage(messageType: Int, message: Any?) {
        if (messageType == MSG_REAPPLY_DECODER) {
            val requested = preference()
            if (requested != appliedPreference) {
                appliedPreference = requested
                val active = codecInfo
                val format = codecInputFormat ?: lastInputFormat
                if (active != null && format != null) {
                    val first = try {
                        candidates(platformSelector, format, requiresSecure, requested).firstOrNull()
                    } catch (_: DecoderQueryException) {
                        null
                    }
                    if (first != null && first.name != active.name) {
                        forceReleaseOnNextFlush = true
                        flushOrReinitializeCodec()
                    }
                }
            }
            return
        }
        super.handleMessage(messageType, message)
    }

    override fun getDurationToProgressUs(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        isBufferFull: Boolean,
    ): Long {
        val dynamicUs = super.getDurationToProgressUs(positionUs, elapsedRealtimeUs, isBufferFull)
        return when {
            highPrecisionClockActive() -> minOf(dynamicUs, HIGH_PRECISION_CLOCK_INTERVAL_US)
            lyricsPrecisionClockActive() -> minOf(dynamicUs, LYRICS_PRECISION_CLOCK_INTERVAL_US)
            else -> dynamicUs
        }
    }

    override fun shouldReinitCodec(): Boolean {
        if (super.shouldReinitCodec()) return true
        val requested = preference()
        if (requested == appliedPreference) return false
        appliedPreference = requested
        val active = codecInfo ?: return false
        val format = codecInputFormat ?: return false
        // Only reselect once per change. Media3 drains buffered samples before opening the new codec.
        // A failed preferred decoder may have fallen back; never retry it on every audio buffer.
        val first = try { candidates(platformSelector, format, requiresSecure, requested).firstOrNull() }
            catch (_: DecoderQueryException) { null }
        return first != null && first.name != active.name
    }

    override fun onCodecInitialized(name: String, configuration: MediaCodecAdapter.Configuration, timestampMs: Long, initializationDurationMs: Long) {
        super.onCodecInitialized(name, configuration, timestampMs, initializationDurationMs)
        hasSyncedState = false
        reportedBypassKey = null
        val info = configuration.codecInfo
        val kind = info.kind()
        val inProc = isInProcessSoftwareDecoder(name)
        runCatching {
            Log.i(
                DECODER_LOG_TAG,
                "event=init name=$name kind=${kind.name} inProc=$inProc " +
                    "mime=${info.mimeType} pref=${appliedPreference.storedValue} initMs=$initializationDurationMs",
            )
        }
        publishActive(
            if (info.mimeType == MimeTypes.AUDIO_RAW) {
                ActiveAudioDecoder(
                    name = "Media3 内置解码",
                    kind = AudioDecoderKind.SOFTWARE,
                    mimeType = lastInputFormat?.containerMimeType ?: MimeTypes.AUDIO_RAW,
                    inProcessSoftware = true,
                )
            } else {
                ActiveAudioDecoder(name, kind, mimeType = lastInputFormat?.sampleMimeType ?: info.mimeType, inProcessSoftware = inProc)
            },
        )
    }

    override fun onCodecReleased(name: String) {
        super.onCodecReleased(name)
        if (!isBypassEnabled) publishActive(null)
    }

    override fun onDisabled() {
        reportedBypassKey = null
        lastInputFormat = null
        super.onDisabled()
        publishActive(null)
    }

    override fun onReset() {
        reportedBypassKey = null
        lastInputFormat = null
        super.onReset()
        publishActive(null)
    }
}
