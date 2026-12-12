package com.songguomusic.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.songguomusic.app.R
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion

private const val FAVORITE_CONFIRMATION_WINDOW_MS = 20_000L

/** A confirmed state change is attributed only to a recent add request on this control. */
internal class FavoriteTapConfirmation(initialFavorite: Boolean?) {
    private var favorite = initialFavorite
    private var requestedAtMs: Long? = null

    fun request(adding: Boolean, nowMs: Long) {
        requestedAtMs = nowMs.takeIf { adding }
    }

    fun update(value: Boolean?, nowMs: Long): Boolean {
        if (value == favorite) return false
        val before = favorite
        favorite = value
        val requested = requestedAtMs
        requestedAtMs = null
        return before == false && value == true && requested != null &&
            nowMs - requested in 0L..FAVORITE_CONFIRMATION_WINDOW_MS
    }
}

internal class FavoriteCelebration(initialFavorite: Boolean?) {
    internal val confirmation = FavoriteTapConfirmation(initialFavorite)
    internal var allowsMotion = false
    internal var pendingCheck by mutableStateOf(false)
    internal var progress by mutableStateOf<Animatable<Float, AnimationVector1D>?>(null)

    fun toggle(isFavorite: Boolean?, action: () -> Unit) {
        val want = allowsMotion && isFavorite == false
        confirmation.request(want, SystemClock.elapsedRealtime())
        if (want) pendingCheck = true else progress = null
        action()
    }
}

@Composable
internal fun rememberFavoriteCelebration(itemKey: String?, isFavorite: Boolean?): FavoriteCelebration {
    val motion = LocalSongMotion.current
    val allowed = itemKey != null && motion.spatialMotionEnabled && LocalDecorativeMotionAllowed.current
    val feedback = remember(itemKey) { FavoriteCelebration(isFavorite) }
    SideEffect {
        feedback.allowsMotion = allowed
        if (!feedback.pendingCheck) {
            feedback.confirmation.update(isFavorite, SystemClock.elapsedRealtime())
            if (!allowed) feedback.confirmation.request(false, 0L)
        }
    }
    if (feedback.pendingCheck) {
        LaunchedEffect(feedback, isFavorite, allowed, motion) {
            val confirmed = feedback.confirmation.update(isFavorite, SystemClock.elapsedRealtime())
            if (!allowed) {
                feedback.confirmation.request(false, 0L)
                feedback.pendingCheck = false
                return@LaunchedEffect
            }
            if (confirmed) {
                feedback.pendingCheck = false
                val burst = Animatable(0f)
                feedback.progress = burst
                try {
                    burst.animateTo(1f, motion.optical(340))
                } finally {
                    if (feedback.progress === burst) feedback.progress = null
                }
            } else if (isFavorite != false) {
                feedback.pendingCheck = false
            }
        }
    }
    return feedback
}

private val FavoriteSparkDirections = listOf(
    Offset(-.72f, -.69f), Offset(.32f, -.95f), Offset(.94f, -.34f),
    Offset(-.98f, .18f), Offset(.69f, .72f), Offset(-.44f, .89f), Offset(.11f, .99f),
)

/** The burst has no layer, timer or drawing work while idle. */
@Composable
internal fun Modifier.favoriteCelebration(feedback: FavoriteCelebration): Modifier {
    val ringTint = SoftLiquidActiveTint
    return drawFavoriteCelebration(feedback, ringTint)
}

private fun Modifier.drawFavoriteCelebration(feedback: FavoriteCelebration, ringTint: Color): Modifier = drawWithCache {
    val ring = Stroke(.9.dp.toPx())
    val lightRing = Stroke(.55.dp.toPx())
    val rayStroke = .9.dp.toPx()
    val dotSize = .95.dp.toPx()
    val rose = Color(0xFFFFA7C3)
    val gold = Color(0xFFFFCB8F)
    val side = size.minDimension
    onDrawWithContent {
        feedback.progress?.value?.let { progress ->
            val remaining = 1f - progress
            val travel = 1f - remaining * remaining
            val alpha = (progress * 12f).coerceAtMost(1f) * remaining
            drawCircle(ringTint, side * (.35f + .37f * travel),
                alpha = alpha * .71f, style = ring)
            drawCircle(rose, side * (.29f + .28f * travel),
                alpha = alpha * remaining * .54f, style = lightRing)
            FavoriteSparkDirections.forEachIndexed { index, direction ->
                val point = center + direction * (side * (.41f + (.30f + .035f * (index % 3)) * travel))
                if (index % 2 == 0) {
                    val ray = dotSize * (.75f + remaining)
                    val x = Offset(ray * .70f, 0f)
                    val y = Offset(0f, ray)
                    val color = if (index % 4 == 0) gold else rose
                    drawLine(color, point - x, point + x, rayStroke, StrokeCap.Round, alpha = alpha)
                    drawLine(color, point - y, point + y, rayStroke, StrokeCap.Round, alpha = alpha)
                } else {
                    drawCircle(rose, dotSize * (.45f + .55f * remaining), point, alpha = alpha)
                }
            }
        }
        drawContent()
    }
}

@Composable
internal fun SoftLiquidFavoriteButton(
    songKey: String?,
    isFavorite: Boolean?,
    enabled: Boolean,
    idleTint: Color,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    iconModifier: Modifier = Modifier,
    canToggle: () -> Boolean = { true },
) {
    val feedback = rememberFavoriteCelebration(songKey, isFavorite)
    GlassIconButton(
        onClick = { if (canToggle()) feedback.toggle(isFavorite, onToggleFavorite) },
        elasticTap = true,
        enabled = enabled,
        modifier = modifier,
    ) {
        SoftLiquidIcon(
            glyph = if (isFavorite == true) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
            contentDescription = stringResource(when (isFavorite) {
                true -> R.string.remove_favorite
                false -> R.string.favorite
                null -> R.string.favorite_unknown
            }),
            tint = when (isFavorite) {
                true -> SoftLiquidActiveTint
                false -> idleTint
                null -> idleTint.copy(alpha = idleTint.alpha * .72f)
            },
            modifier = iconModifier.favoriteCelebration(feedback),
        )
    }
}
