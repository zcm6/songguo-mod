package com.songguomusic.app.ui.screens.immersive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.dp
import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import com.songguomusic.app.ui.components.artworkDiffusion
import com.songguomusic.app.ui.components.captureGlassBackdrop
import com.songguomusic.app.ui.components.immersiveGlassLight
import com.songguomusic.app.ui.components.liquidGlassMaterial
import com.songguomusic.app.visual.emily.EmilyAnalysisAuthority
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Only surfaces which still draw glass may keep this page's inner producer alive. */
internal fun immersiveCaptureNeeded(
    shelfRequested: Boolean,
    shelfReveal: Float,
    retainedDetail: Boolean,
    shelfFacesActive: Boolean,
    hasCards: Boolean,
    sceneRetry: Boolean,
    detailRetry: Boolean,
    detailReveal: Float,
): Boolean = ((shelfRequested || shelfReveal > .001f) && !retainedDetail) ||
    (shelfFacesActive && shelfReveal > .001f && hasCards) ||
    sceneRetry || (detailRetry && detailReveal > .001f)

/** Keep an already-presented stage and its lyrics alive while predictive back seeks or cancels (STARTED). */
internal fun immersiveVisualActive(
    isPageActive: Boolean,
    resumed: Boolean,
    started: Boolean,
    hasBeenResumed: Boolean,
    activityResumed: Boolean,
): Boolean = isPageActive && (resumed || (started && hasBeenResumed && activityResumed))

/** Entry preparation applies only before first RESUMED presentation, never on predictive back. */
internal fun immersivePrepareEntryEligible(
    isPageActive: Boolean,
    started: Boolean,
    resumed: Boolean,
    hasBeenResumed: Boolean,
    activityResumed: Boolean,
    windowFocused: Boolean,
): Boolean = isPageActive && started && !resumed && !hasBeenResumed && activityResumed && windowFocused

/** Stage orbit/pinch gestures stay disabled while predictive back is active even though visuals stay live. */
internal fun immersiveInteractive(
    isPageActive: Boolean,
    resumed: Boolean,
    backGestureActive: Boolean,
    detailOpen: Boolean,
    globalQueueOpen: Boolean,
    hasFailure: Boolean,
): Boolean = isPageActive && resumed && !backGestureActive && !detailOpen && !globalQueueOpen && !hasFailure

/** A restarted producer must publish a fresh record before its foreground may read it. */
internal class ImmersiveCaptureLease {
    private var enabled = false
    private var firstFreshRecord = Long.MAX_VALUE

    fun update(wanted: Boolean, completedRecord: Long) {
        if (wanted && !enabled) firstFreshRecord = completedRecord + 1L
        enabled = wanted
    }

    fun foregroundReady(completedRecord: Long, attached: Boolean, validLayer: Boolean): Boolean =
        !enabled || attached && validLayer && completedRecord >= firstFreshRecord
}

/** Song lenses share the screen-aligned artwork and optical film of the player. */
internal fun Modifier.stageRowGlass(accent: Color, emphasis: Float): Modifier = composed {
    val shape = RoundedCornerShape(16.dp)
    val light = emphasis.coerceIn(0f, 1f)
    val base = if (LocalLiquidGlassMaterialMode.current != null) Modifier.liquidGlassMaterial(
        shape,
        role = com.songguomusic.app.ui.glass.UiLayerSpec.ContentCardRole,
    )
        else Modifier.clip(shape).artworkDiffusion().immersiveGlassLight(accent, shape)
    base.drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawWithContent {
            drawRect(Color.White.copy(alpha = .035f * light))
            drawContent()
            drawOutline(outline, Color.White.copy(alpha = .18f * light), style = Stroke(.7.dp.toPx()))
        }
    }
}

internal const val StageArtworkRequestSize = 384

/** The existing stage key includes online account identity; a changed URI is a different cover. */
internal data class StageArtworkIdentity(val playlistKey: String, val artworkUri: String, val requestSize: Int) {
    init {
        require(playlistKey.isNotBlank())
        require(artworkUri.isNotBlank())
        require(requestSize > 0)
    }
}

/** Current metadata is supplied by the owner, never inferred from a stale Scene card. */
internal fun stageArtworkIdentity(requested: ImmersivePlaylist, current: ImmersivePlaylist?): StageArtworkIdentity? {
    if (current == null || requested.key != current.key || requested.source != current.source || requested.artwork != current.artwork) return null
    val uri = current.artwork?.takeIf(String::isNotBlank) ?: return null
    return StageArtworkIdentity(current.key, uri, StageArtworkRequestSize)
}

/** Main-thread completed-value ownership only. Loading stays in the caller's cancellable job.
 * Dropping an entry never disposes a shared image, and old published maps are never mutated. */
internal class StageArtworkCache<T : Any>(private val capacity: Int = 7, private val isUsable: (T) -> Boolean = { true }) {
    init { require(capacity in 1..7) }

    private val _entries = MutableStateFlow<Map<StageArtworkIdentity, T>>(emptyMap())
    val entries = _entries.asStateFlow()

    fun matching(identity: StageArtworkIdentity): T? = _entries.value[identity]?.takeIf(isUsable)

    suspend fun loadIfMissing(identity: StageArtworkIdentity, isCurrent: (StageArtworkIdentity) -> Boolean, load: suspend () -> T?) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent(identity) || matching(identity) != null) return
        val loaded = load() ?: return
        currentCoroutineContext().ensureActive()
        if (!isCurrent(identity) || !isUsable(loaded)) return
        val next = LinkedHashMap(_entries.value)
        next.remove(identity)
        next[identity] = loaded
        while (next.size > capacity) next.remove(next.keys.first())
        _entries.value = next.toMap()
    }

    fun retain(isCurrent: (StageArtworkIdentity) -> Boolean) {
        _entries.value = _entries.value.filter { (identity, value) -> isCurrent(identity) && isUsable(value) }
    }

    fun clear() { _entries.value = emptyMap() }
}

/** Same body -> glass contract as GlassBackgroundSurface, scoped to this inner stage only.
 * The producer tree stays mounted when capture sleeps. AppRoot's independent source is untouched. */
@Composable
internal fun ImmersiveGlassBackgroundSurface(
    modifier: Modifier = Modifier,
    background: Modifier,
    captureEnabled: Boolean,
    backgroundContent: @Composable BoxScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val source = remember(layer) { CoverBackdrop(layer).also {
        it.backgroundOnly = true
        it.diagnosticRole = RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_INNER
    } }
    val lease = remember(source) { ImmersiveCaptureLease() }
    SideEffect { lease.update(captureEnabled, Snapshot.withoutReadObservation { source.contentSignal }) }
    // Keep the native stage's compositing boundary while only its extra recording sleeps.
    val capture = if (captureEnabled) Modifier.captureGlassBackdrop(source) else Modifier.graphicsLayer()
    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides source) {
        Box(modifier) {
            Box(Modifier.matchParentSize().then(capture).then(background), content = backgroundContent)
            Box(Modifier.matchParentSize().drawWithContent {
                if (!captureEnabled || lease.foregroundReady(source.contentSignal,
                        source.coordinates?.isAttached == true,
                        !source.layer.isReleased && source.layer.size.width > 0 && source.layer.size.height > 0)) {
                    drawContent()
                }
            }, content = content)
        }
    }
}

/** Native-only comparison identity; it contains no raw credential or account identifier. */
internal data class EmilyAnalysisSourceScope(
    val source: String, private val identity: String, val known: Boolean,
    val rightsDeadlineMs: Long = Long.MAX_VALUE,
)

internal fun analysisScopeDigest(vararg values: String?): String {
    val encoded = buildString { values.forEach { value ->
        if (value == null) append("-1:") else append(value.length).append(':').append(value)
    } }
    return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal fun analysisSourceScope(
    source: String, credentialStamp: String?, accountId: String? = null,
    loggedIn: Boolean = false, rightsKnown: Boolean = false, rightsTag: String = "unknown",
    rightsDeadlineMs: Long = Long.MAX_VALUE, nowMs: Long = System.currentTimeMillis(),
): EmilyAnalysisSourceScope = EmilyAnalysisSourceScope(
    source, analysisScopeDigest(credentialStamp, accountId, loggedIn.toString(), rightsKnown.toString(),
        rightsTag, rightsDeadlineMs.toString()),
    !credentialStamp.isNullOrBlank() && !accountId.isNullOrBlank() && loggedIn && rightsKnown && rightsDeadlineMs > nowMs,
    rightsDeadlineMs,
)

/** A new stored credential must never temporarily inherit the old account's known rights. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> fencedAnalysisScopes(
    source: String, stamps: Flow<String?>, sessions: () -> Flow<T?>,
    readStamp: suspend () -> String?, scope: (T?, String) -> EmilyAnalysisSourceScope,
): Flow<EmilyAnalysisSourceScope> = stamps.distinctUntilChanged().flatMapLatest { stamp ->
    flow {
        emit(analysisSourceScope(source, stamp))
        if (stamp.isNullOrBlank()) return@flow
        emitAll(sessions().map { session ->
            if (readStamp() == stamp) scope(session, stamp) else analysisSourceScope(source, stamp)
        })
    }.catch { error ->
        if (error is CancellationException) throw error
        emit(analysisSourceScope(source, stamp))
    }
}.catch { error ->
    if (error is CancellationException) throw error
    emit(analysisSourceScope(source, null))
}.distinctUntilChanged().flowOn(Dispatchers.Default)

internal class EmilyAnalysisAuthorityTracker {
    private var previous: List<EmilyAnalysisSourceScope>? = null
    private var authority = EmilyAnalysisAuthority(EmilyAnalysisAuthority.nextEpoch(), emptySet())

    fun update(scopes: List<EmilyAnalysisSourceScope>): EmilyAnalysisAuthority {
        if (scopes == previous) return authority
        previous = scopes.toList()
        val known = scopes.filter { it.known }
        authority = EmilyAnalysisAuthority(EmilyAnalysisAuthority.nextEpoch(),
            known.mapTo(mutableSetOf("LOCAL")) { it.source }.toSet(),
            known.minOfOrNull { it.rightsDeadlineMs } ?: Long.MAX_VALUE)
        return authority
    }
}
