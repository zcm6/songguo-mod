package com.songguomusic.app.ui.components

import android.graphics.Matrix
import android.graphics.SweepGradient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.remote.QishuiBusinessRejection
import com.songguomusic.app.data.remote.QqMusicuRejected
import com.songguomusic.app.data.remote.QqSongHeartException
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.rememberAccountHaloPhase
import com.songguomusic.app.ui.components.chrome.songChromeNavigationBody
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionDurations
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow

internal data class ActionNotice(val message: String, val failure: Boolean, val postedAt: Long)

/** Results are short-lived and conflated so rapid actions never build a queue of banners. */
internal object AppNoticeCenter {
    private val channel = Channel<ActionNotice>(Channel.CONFLATED)
    val notices = channel.receiveAsFlow()

    fun post(message: String, failure: Boolean = false) {
        if (message.isNotBlank()) channel.trySend(ActionNotice(message, failure, System.nanoTime() / 1_000_000L))
    }

    fun postFailure(message: String, error: Throwable) {
        val detail = when (error) {
            is CancellationException -> throw error
            is QqSongHeartException -> error.userMessage
            is QqMusicuRejected, is QishuiBusinessRejection -> error.message
            else -> null
        }
        post(detail ?: message, failure = true)
    }
}

private val NoticeCapsule = RoundedCornerShape(percent = 50)

@Composable
internal fun TopActionNoticeHost(
    modifier: Modifier = Modifier,
    onPresentationChanged: (Boolean) -> Unit = {},
) {
    val accessibility = LocalAccessibilityManager.current
    val motion = LocalSongMotion.current
    val visibility = remember { MutableTransitionState(false) }
    var shown by remember { mutableStateOf<ActionNotice?>(null) }
    val phase = rememberAccountHaloPhase { visibility.targetState }
    LaunchedEffect(accessibility) {
        var latest: ActionNotice? = null
        AppNoticeCenter.notices.filter { notice ->
            val previous = latest
            System.nanoTime() / 1_000_000L - notice.postedAt <= 3_000L &&
                (previous == null || previous.message != notice.message || previous.failure != notice.failure ||
                    notice.postedAt - previous.postedAt >= 1_000L)
        }.collectLatest { notice ->
            latest = notice
            shown = notice
            visibility.targetState = true
            val duration = if (notice.failure) 2_700L else 1_900L
            delay(accessibility?.calculateRecommendedTimeoutMillis(duration, containsText = true) ?: duration)
            visibility.targetState = false
        }
    }

    val notifyPresentation by rememberUpdatedState(onPresentationChanged)
    val present = visibility.targetState || visibility.currentState || !visibility.isIdle
    SideEffect { notifyPresentation(present) }
    DisposableEffect(Unit) { onDispose { notifyPresentation(false) } }
    val slide = with(LocalDensity.current) { 8.dp.roundToPx() }
    val enter = fadeIn(motion.fade(SongMotionDurations.COLOR)) +
        if (motion.spatialMotionEnabled) slideInVertically(motion.micro(SongMotionDurations.MICRO_EMPHASIZED)) { -slide }
        else androidx.compose.animation.EnterTransition.None
    val exit = fadeOut(motion.fade(SongMotionDurations.MICRO)) +
        if (motion.spatialMotionEnabled) slideOutVertically(motion.micro(SongMotionDurations.MICRO)) { -slide }
        else androidx.compose.animation.ExitTransition.None
    AnimatedVisibility(visibleState = visibility, modifier = modifier.padding(horizontal = 20.dp), enter = enter, exit = exit) {
        shown?.let { TopActionNotice(it, phase, visibility.targetState, !motion.animationsEnabled) }
    }
}

@Composable
private fun TopActionNotice(notice: ActionNotice, phase: FloatState, active: Boolean, reducedMotion: Boolean) {
    val dark = !LocalGlassDarkInk.current
    val ink = if (dark) Color(0xFFFAFBFD) else Color(0xFF14171C)
    val shadow = with(LocalDensity.current) {
        Shadow(if (dark) Color.Black.copy(alpha = .76f) else Color.White.copy(alpha = .72f), blurRadius = 2.dp.toPx())
    }
    ProvideSongChromePlaybackMaterial(
        source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
        dark = dark,
        reducedMotion = reducedMotion,
    ) {
        Box(
            Modifier.widthIn(max = 370.dp).heightIn(min = 44.dp)
                .clearAndSetSemantics {
                    testTag = "top_action_notice"
                    if (active) {
                        liveRegion = LiveRegionMode.Polite
                        text = AnnotatedString(notice.message)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.matchParentSize().songChromeNavigationBody(NoticeCapsule))
            Text(notice.message, modifier = Modifier.padding(horizontal = 19.dp, vertical = 9.dp),
                maxLines = 3, overflow = TextOverflow.Ellipsis, color = ink, fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.bodyMedium.copy(shadow = shadow))
            Box(Modifier.matchParentSize().noticePrismaticRim(phase))
        }
    }
}

/** The color moves independently of the glass and stays on its perimeter. */
private fun Modifier.noticePrismaticRim(phase: FloatState): Modifier = drawWithCache {
    val rimCenter = Offset(size.width * .5f, size.height * .5f)
    val sweep = SweepGradient(rimCenter.x, rimCenter.y, intArrayOf(
        Color(0x5890DFFF).toArgb(), Color(0xD0E4FFFF).toArgb(), Color(0xE8FFD779).toArgb(),
        Color(0xA0FF737D).toArgb(), Color(0x60595DB0).toArgb(), Color(0xC4689DFF).toArgb(),
        Color(0xDEE4FEFF).toArgb(), Color(0xBAFFBE7A).toArgb(), Color(0x5890DFFF).toArgb(),
    ), null)
    val rotation = Matrix()
    val brush = ShaderBrush(sweep)
    val inset = 1.dp.toPx()
    val edge = Stroke(1.1.dp.toPx())
    val glow = Stroke(3.2.dp.toPx())
    val bounds = Size((size.width - 2f * inset).coerceAtLeast(0f), (size.height - 2f * inset).coerceAtLeast(0f))
    val radius = CornerRadius(bounds.minDimension * .5f)
    onDrawBehind {
        rotation.setRotate(phase.floatValue * 360f, rimCenter.x, rimCenter.y)
        sweep.setLocalMatrix(rotation)
        drawRoundRect(brush, Offset(inset, inset), bounds, radius, alpha = .24f, style = glow)
        drawRoundRect(brush, Offset(inset, inset), bounds, radius, alpha = .88f, style = edge)
    }
}
