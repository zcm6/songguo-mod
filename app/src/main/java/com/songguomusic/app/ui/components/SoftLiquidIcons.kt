package com.songguomusic.app.ui.components

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import com.songguomusic.app.ui.motion.LocalSongMotion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import com.songguomusic.app.R
import java.util.WeakHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** 附件原图中的中性珍珠白。 */
val SoftLiquidPearlWhite = Color(0xFFF6F1E6)

internal val SoftLiquidActiveOnLight = Color(0xFFBE102F)
private val SoftLiquidActiveOnDark = Color(0xFFFF7085)

/** Selected navigation foreground colors. */
internal object SoftLiquidNavigationSelection {
    val icon = Color(0xFFFA233B)
    val label = SoftLiquidActiveOnLight
}

/** Active foreground follows the surface's existing ink polarity. */
val SoftLiquidActiveTint: Color
    @Composable get() = if (LocalGlassDarkInk.current ||
        (LocalCoverAmbient.current == null && MaterialTheme.colorScheme.onSurface.luminance() < .4f)
    ) SoftLiquidActiveOnLight else SoftLiquidActiveOnDark

/**
 * 从用户提供的 Soft Liquid 图标总览图中逐个无损提取的公共图标语义。
 *
 * 原图资源保留珍珠质感和内部高光；补充语义使用同材质的静态矢量。
 * 资源本身没有底板或玻璃背景。
 */
enum class SoftLiquidGlyph {
    PREVIOUS,
    NEXT,
    PLAY,
    PAUSE,
    SHUFFLE,
    REPEAT_ONE,
    SEQUENTIAL,
    LOOP_ALL,
    FAVORITE_OUTLINE,
    FAVORITE_FILLED,
    QUEUE,
    TIMER,
    COMMENT,
    SETTINGS,
    HOME,
    LIBRARY,
    IMMERSIVE,
    USER,
    APPEARANCE,
    DEDICATED_SOURCE_DOWNLOAD,
    WALLPAPER,
    PLAYBACK_SEARCH,
    LISTENING_ARCHIVE,
    BACKUP_RESTORE,
    BACKUP_EXPORT,
    BACKUP_IMPORT,
    UPDATE_DOWNLOAD,
    UPDATE_REFRESH,
    UPDATE_UPGRADE,
    UPDATE_READY,
    UPDATE_NOTES,
    STATEMENT,
    ALBUM,
}

/**
 * 显示附件原图和沿用珍珠材质补绘的语义矢量，不套用 Material Icon。
 *
 * 默认态不加 ColorFilter，以完整保留原图的珍珠白、高光和柔和暗部。激活态只做颜色
 * 调制，仍保留原始明暗纹理。Alpha 单独作用于整张图，因此时钟指针、Home 门洞和
 * Library 音符等镂空区域始终保持透明。
 */
@Composable
fun SoftLiquidIcon(
    glyph: SoftLiquidGlyph,
    tint: Color = SoftLiquidPearlWhite,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    if (glyph == SoftLiquidGlyph.FAVORITE_OUTLINE || glyph == SoftLiquidGlyph.FAVORITE_FILLED) {
        SoftLiquidFavoriteIcon(tint, contentDescription, modifier)
        return
    }
    val states = softLiquidStateGlyphs(glyph)
    if (states != null) {
        // A repeated PLAY -> PAUSE -> PLAY retargets the weights already on screen. It must
        // not recreate PLAY at alpha zero or retain a second semantic image during the blend.
        val weights = remember(states) {
            Animatable(softLiquidGlyphTargetWeights(states.indexOf(glyph)), SoftLiquidGlyphWeights.VectorConverter)
        }
        LaunchedEffect(glyph, motion, weights) {
            val target = softLiquidGlyphTargetWeights(states.indexOf(glyph))
            if (!motion.animationsEnabled) weights.snapTo(target)
            else weights.animateTo(target, motion.fade())
        }
        val semantics = if (contentDescription == null) Modifier else Modifier.semantics {
            this.contentDescription = contentDescription
            role = Role.Image
        }
        Box(modifier.then(semantics), contentAlignment = Alignment.Center) {
            states.forEachIndexed { index, state ->
                val opacity = {
                    if (motion.animationsEnabled) weights.value[index].coerceIn(0f, 1f)
                    else if (state == glyph) 1f else 0f
                }
                SoftLiquidIconImage(state, tint, null, Modifier
                    // Zero-weight states retain their bounded slot but submit no pixels.
                    .drawWithContent { if (opacity() > 0f) drawContent() }
                    .graphicsLayer { alpha = opacity() })
            }
        }
    } else SoftLiquidIconImage(glyph, tint, contentDescription, modifier)
}

/** A favorite keeps one image while its tint changes, allocating an animation only on real updates. */
@Composable
private fun SoftLiquidFavoriteIcon(tint: Color, contentDescription: String?, modifier: Modifier) {
    val targetModulation = if (preservesOriginalSoftLiquidPearl(tint)) Color.White else tint
    val targetOpacity = tint.alpha.coerceIn(0f, 1f)
    var settledModulation by remember { mutableStateOf(targetModulation) }
    var settledOpacity by remember { mutableFloatStateOf(targetOpacity) }
    var fromModulation by remember { mutableStateOf(targetModulation) }
    var fromOpacity by remember { mutableFloatStateOf(targetOpacity) }
    var transition by remember { mutableStateOf<Animatable<Float, *>?>(null) }

    if (settledModulation != targetModulation || settledOpacity != targetOpacity) {
        val currentProgress = transition?.value ?: 1f
        fromModulation = lerp(fromModulation, settledModulation, currentProgress)
        fromOpacity = fromOpacity + (settledOpacity - fromOpacity) * currentProgress
        settledModulation = targetModulation
        settledOpacity = targetOpacity
        transition = Animatable(0f)
    }

    val activeTransition = transition
    if (activeTransition != null) {
        val motion = LocalSongMotion.current
        LaunchedEffect(activeTransition, settledModulation, settledOpacity) {
            activeTransition.animateTo(1f, motion.fade())
            fromModulation = settledModulation
            fromOpacity = settledOpacity
            if (transition === activeTransition) transition = null
        }
    }

    val progress = activeTransition?.value ?: 1f
    val modulation = if (activeTransition == null) targetModulation else lerp(fromModulation, settledModulation, progress)
    val opacity = if (activeTransition == null) targetOpacity else fromOpacity + (settledOpacity - fromOpacity) * progress
    Image(
        painter = softLiquidPainter(R.drawable.soft_liquid_favorite),
        contentDescription = contentDescription,
        modifier = modifier.alpha(opacity),
        contentScale = ContentScale.Fit,
        colorFilter = if (modulation == Color.White) null else
            ColorFilter.tint(modulation, blendMode = BlendMode.Modulate),
    )
}

private fun preservesOriginalSoftLiquidPearl(tint: Color): Boolean =
    tint.red >= 0.94f && tint.green >= 0.92f && tint.blue >= 0.88f

@Composable
private fun SoftLiquidIconImage(glyph: SoftLiquidGlyph, tint: Color, contentDescription: String?, modifier: Modifier) {
    val preserveOriginalPearl = preservesOriginalSoftLiquidPearl(tint)
    Image(
        painter = softLiquidPainter(softLiquidDrawableFor(glyph)),
        contentDescription = contentDescription,
        modifier = modifier.alpha(tint.alpha.coerceIn(0f, 1f)),
        contentScale = ContentScale.Fit,
        colorFilter = if (preserveOriginalPearl) {
            null
        } else {
            ColorFilter.tint(
                color = tint,
                blendMode = BlendMode.Modulate,
            )
        },
    )
}

private val softLiquidPlaybackArt = intArrayOf(
    R.drawable.soft_liquid_previous, R.drawable.soft_liquid_next,
    R.drawable.soft_liquid_play, R.drawable.soft_liquid_pause,
    R.drawable.soft_liquid_shuffle, R.drawable.soft_liquid_repeat_one,
    R.drawable.soft_liquid_sequential, R.drawable.soft_liquid_loop_all,
    R.drawable.soft_liquid_favorite, R.drawable.soft_liquid_queue,
    R.drawable.soft_liquid_comment,
)
private val softLiquidRasterArt = softLiquidPlaybackArt.toSet() + setOf(
    R.drawable.soft_liquid_timer, R.drawable.soft_liquid_home, R.drawable.soft_liquid_library,
)
// These bundled PNGs live in drawable-nodpi. Retain only their pixels per Resources
// instance, so moving a surface never has to share a Painter's mutable draw state.
private val softLiquidBitmaps = WeakHashMap<Resources, MutableMap<Int, ImageBitmap>>()

private fun softLiquidBitmap(resources: Resources, @DrawableRes id: Int): ImageBitmap {
    synchronized(softLiquidBitmaps) { softLiquidBitmaps[resources]?.get(id) }?.let { return it }
    // Decode outside the lock so an early tap can use the normal synchronous fallback.
    val bitmap = ImageBitmap.imageResource(resources, id)
    return synchronized(softLiquidBitmaps) {
        softLiquidBitmaps.getOrPut(resources) { mutableMapOf() }.getOrPut(id) { bitmap }
    }
}

@Composable
private fun softLiquidPainter(@DrawableRes id: Int): Painter {
    if (id !in softLiquidRasterArt) return painterResource(id)
    val resources = LocalResources.current
    return remember(resources, id) { BitmapPainter(softLiquidBitmap(resources, id)) }
}

internal suspend fun prepareSoftLiquidPlaybackArtwork(resources: Resources) {
    for (id in softLiquidPlaybackArt) {
        coroutineContext.ensureActive()
        softLiquidBitmap(resources, id)
    }
}

/**
 * 附件图标库没有 Settings，因此补充一枚常见的圆润齿轮。资源使用珍珠白到暖灰的
 * 内部渐变，并保留真正透明的中心孔；没有额外底板或边框。
 */
@Composable
fun SoftLiquidSettingsIcon(
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = SoftLiquidPearlWhite,
) {
    SoftLiquidIcon(
        glyph = SoftLiquidGlyph.SETTINGS,
        tint = tint,
        contentDescription = contentDescription,
        modifier = modifier,
    )
}

@DrawableRes
internal fun softLiquidDrawableFor(glyph: SoftLiquidGlyph): Int = when (glyph) {
    SoftLiquidGlyph.PREVIOUS -> R.drawable.soft_liquid_previous
    SoftLiquidGlyph.NEXT -> R.drawable.soft_liquid_next
    SoftLiquidGlyph.PLAY -> R.drawable.soft_liquid_play
    SoftLiquidGlyph.PAUSE -> R.drawable.soft_liquid_pause
    SoftLiquidGlyph.SHUFFLE -> R.drawable.soft_liquid_shuffle
    SoftLiquidGlyph.REPEAT_ONE -> R.drawable.soft_liquid_repeat_one
    SoftLiquidGlyph.SEQUENTIAL -> R.drawable.soft_liquid_sequential
    SoftLiquidGlyph.LOOP_ALL -> R.drawable.soft_liquid_loop_all
    SoftLiquidGlyph.FAVORITE_OUTLINE,
    SoftLiquidGlyph.FAVORITE_FILLED -> R.drawable.soft_liquid_favorite
    SoftLiquidGlyph.QUEUE -> R.drawable.soft_liquid_queue
    SoftLiquidGlyph.TIMER -> R.drawable.soft_liquid_timer
    SoftLiquidGlyph.COMMENT -> R.drawable.soft_liquid_comment
    SoftLiquidGlyph.SETTINGS -> R.drawable.soft_liquid_settings
    SoftLiquidGlyph.HOME -> R.drawable.soft_liquid_home
    SoftLiquidGlyph.LIBRARY -> R.drawable.soft_liquid_library
    SoftLiquidGlyph.IMMERSIVE -> R.drawable.soft_liquid_immersive
    SoftLiquidGlyph.USER -> R.drawable.soft_liquid_user
    SoftLiquidGlyph.APPEARANCE -> R.drawable.soft_liquid_appearance
    SoftLiquidGlyph.DEDICATED_SOURCE_DOWNLOAD -> R.drawable.soft_liquid_dedicated_source
    SoftLiquidGlyph.WALLPAPER -> R.drawable.soft_liquid_wallpaper
    SoftLiquidGlyph.PLAYBACK_SEARCH -> R.drawable.soft_liquid_playback_search
    SoftLiquidGlyph.LISTENING_ARCHIVE -> R.drawable.soft_liquid_listening_archive
    SoftLiquidGlyph.BACKUP_RESTORE -> R.drawable.soft_liquid_backup_restore
    SoftLiquidGlyph.BACKUP_EXPORT -> R.drawable.soft_liquid_backup_export
    SoftLiquidGlyph.BACKUP_IMPORT -> R.drawable.soft_liquid_backup_import
    SoftLiquidGlyph.UPDATE_DOWNLOAD -> R.drawable.soft_liquid_update_download
    SoftLiquidGlyph.UPDATE_REFRESH -> R.drawable.soft_liquid_update_refresh
    SoftLiquidGlyph.UPDATE_UPGRADE -> R.drawable.soft_liquid_update_upgrade
    SoftLiquidGlyph.UPDATE_READY -> R.drawable.soft_liquid_update_ready
    SoftLiquidGlyph.UPDATE_NOTES -> R.drawable.soft_liquid_update_notes
    SoftLiquidGlyph.STATEMENT -> R.drawable.soft_liquid_statement
    SoftLiquidGlyph.ALBUM -> R.drawable.soft_liquid_album
}

