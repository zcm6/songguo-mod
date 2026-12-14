package com.songguomusic.app.ui.components

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.prefs.ONBOARDING_SKIP_ALL_TOKEN
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.theme.SongText as Text
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Screen-coordinate anchor registry: zero Compose State writes during normal browsing/scrolling
 * (`listening == false`). Only while the onboarding popup is active does it publish layout updates
 * so every spotlight locks onto exact physical screen pixels regardless of Popup window insets.
 */
internal class OnboardingAnchorRegistry {
    private data class Entry(val token: Any, val rectOnScreen: Rect)

    private val anchors = HashMap<String, Entry>(24)
    @Volatile var listening: Boolean = false
    val version = mutableIntStateOf(0)
    val accountSheetExpanded = mutableStateOf(false)

    fun update(key: String, token: Any, rectOnScreen: Rect) {
        if (rectOnScreen.width <= 1f || rectOnScreen.height <= 1f) return
        val prev = anchors[key]
        if (prev != null && prev.token === token &&
            kotlin.math.abs(prev.rectOnScreen.left - rectOnScreen.left) < 0.5f &&
            kotlin.math.abs(prev.rectOnScreen.top - rectOnScreen.top) < 0.5f &&
            kotlin.math.abs(prev.rectOnScreen.right - rectOnScreen.right) < 0.5f &&
            kotlin.math.abs(prev.rectOnScreen.bottom - rectOnScreen.bottom) < 0.5f
        ) {
            return
        }
        anchors[key] = Entry(token, rectOnScreen)
        if (listening) {
            version.intValue += 1
        }
    }

    fun clear(key: String, token: Any) {
        val prev = anchors[key]
        if (prev != null && prev.token === token) {
            anchors.remove(key)
            if (listening) {
                version.intValue += 1
            }
        }
    }

    fun get(key: String): Rect? = anchors[key]?.rectOnScreen
}

internal val LocalOnboardingAnchors = staticCompositionLocalOf { OnboardingAnchorRegistry() }

internal fun Modifier.onboardingAnchor(key: String, enabled: Boolean = true): Modifier = composed {
    if (!enabled) return@composed this
    val registry = LocalOnboardingAnchors.current
    val token = remember { Any() }
    DisposableEffect(registry, key, token) {
        onDispose { registry.clear(key, token) }
    }
    onGloballyPositioned { coords ->
        if (coords.isAttached) {
            val pos = coords.positionOnScreen()
            val w = coords.size.width.toFloat()
            val h = coords.size.height.toFloat()
            if (w > 1f && h > 1f) {
                registry.update(key, token, Rect(pos.x, pos.y, pos.x + w, pos.y + h))
            }
        }
    }
}

internal enum class SpotlightShapeKind { ROUNDED_RECT, CIRCLE }

internal data class OnboardingStep(
    val id: String,
    val title: String,
    val detail: String,
    val anchorKey: String? = null,
    val fallbackAnchorKey: String? = null,
    val shapeKind: SpotlightShapeKind = SpotlightShapeKind.ROUNDED_RECT,
    val cornerRadiusDp: Float = 24f,
    val paddingDp: Float = 6f,
    /** Fallback normalized rect (leftF, topF, rightF, bottomF) within safe viewport when anchor is absent. */
    val fallbackLeftF: Float,
    val fallbackTopF: Float,
    val fallbackRightF: Float,
    val fallbackBottomF: Float,
    /** Prefer placing tooltip below the target when true, above when false. */
    val preferTooltipBelow: Boolean = true,
)

internal enum class OnboardingScene(
    val id: String,
    val sceneLabel: String,
    val accent: Color,
    val steps: List<OnboardingStep>,
) {
    HOME(
        id = "home",
        sceneLabel = "主页",
        accent = Color(0xFFFF7A5C),
        steps = listOf(
            OnboardingStep(
                id = "home_card_edit",
                title = "长按卡片自由编辑主页",
                detail = "长按任意主页卡片进入编辑态，向上拖到顶部收纳箱即可移除，点收纳箱可随时拖回。",
                anchorKey = "home_card",
                cornerRadiusDp = 26f,
                paddingDp = 4f,
                fallbackLeftF = 0.055f,
                fallbackTopF = 0.145f,
                fallbackRightF = 0.945f,
                fallbackBottomF = 0.275f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "home_account_switch",
                title = "切源、登录与扫码小技巧",
                detail = "点右下角彩边圆钮切换音源或登录账号（切源不打断播放）；扫码登录时可截图保存，再用对应平台 App 扫一扫完成登录。",
                anchorKey = "chrome_account",
                shapeKind = SpotlightShapeKind.CIRCLE,
                paddingDp = 6f,
                fallbackLeftF = 0.77f,
                fallbackTopF = 0.895f,
                fallbackRightF = 0.94f,
                fallbackBottomF = 0.972f,
                preferTooltipBelow = false,
            ),
        ),
    ),
    ACCOUNT(
        id = "account",
        sceneLabel = "音源与账号",
        accent = Color(0xFFFF8F6B),
        steps = listOf(
            OnboardingStep(
                id = "account_swipe_expand",
                title = "上滑展开全部音源，下滑收起",
                detail = "在账号卡片上向上滑动（或点顶部小箭头）可展开全部内置音源与插件管理列表；向下滑动卡片可快速收起。",
                anchorKey = "account_sheet_hint",
                fallbackAnchorKey = "account_sheet_card",
                cornerRadiusDp = 24f,
                paddingDp = 6f,
                fallbackLeftF = 0.16f,
                fallbackTopF = 0.56f,
                fallbackRightF = 0.95f,
                fallbackBottomF = 0.66f,
                preferTooltipBelow = false,
            ),
        ),
    ),
    ACCOUNT_EXPANDED(
        id = "account_expanded",
        sceneLabel = "完整账号管理",
        accent = Color(0xFFFF8F6B),
        steps = listOf(
            OnboardingStep(
                id = "account_card_actions",
                title = "点头像刷新 · 截图扫码登录",
                detail = "点账号头像可立即刷新歌单状态，连点两次退出按钮可安全登出；扫码登录支持截图保存后用对应平台 App 扫一扫。",
                anchorKey = "account_sheet_card",
                cornerRadiusDp = 30f,
                paddingDp = 4f,
                fallbackLeftF = 0.14f,
                fallbackTopF = 0.28f,
                fallbackRightF = 0.955f,
                fallbackBottomF = 0.86f,
                preferTooltipBelow = false,
            ),
        ),
    ),
    LIBRARY(
        id = "library",
        sceneLabel = "音乐库",
        accent = Color(0xFF70B8FF),
        steps = listOf(
            OnboardingStep(
                id = "library_categories",
                title = "顶部分类栏与新建歌单",
                detail = "在这里切换近期、我的、收藏、专辑与歌手；点最右侧玻璃圆钮可新建当前音源歌单。",
                anchorKey = "library_tabs",
                cornerRadiusDp = 26f,
                paddingDp = 5f,
                fallbackLeftF = 0.042f,
                fallbackTopF = 0.093f,
                fallbackRightF = 0.958f,
                fallbackBottomF = 0.168f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "library_reorder",
                title = "长按歌单上下拖动调整顺序",
                detail = "在「我的」和「收藏」歌单列表中，长按任意歌单并上下拖动即可自由调整排序，松手自动保存。",
                anchorKey = "library_first_playlist",
                cornerRadiusDp = 24f,
                paddingDp = 4f,
                fallbackLeftF = 0.045f,
                fallbackTopF = 0.180f,
                fallbackRightF = 0.955f,
                fallbackBottomF = 0.282f,
                preferTooltipBelow = true,
            ),
        ),
    ),
    ARCHIVE(
        id = "archive",
        sceneLabel = "时光藏馆",
        accent = Color(0xFFFF7A98),
        steps = listOf(
            OnboardingStep(
                id = "archive_wall",
                title = "横滑封面墙 · 点日回听",
                detail = "10 周封面日历墙支持左右连续横滑，点任意有封面的日期可展开当周曲目并一键回听。",
                anchorKey = "archive_wall",
                cornerRadiusDp = 28f,
                paddingDp = 4f,
                fallbackLeftF = 0.055f,
                fallbackTopF = 0.145f,
                fallbackRightF = 0.945f,
                fallbackBottomF = 0.505f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "archive_curve",
                title = "聆听曲线与维度切换",
                detail = "下方曲线支持左右横滑查看趋势，点击「分钟 / 首数」玻璃胶囊可连续切换统计维度。",
                anchorKey = "archive_curve",
                cornerRadiusDp = 24f,
                paddingDp = 6f,
                fallbackLeftF = 0.055f,
                fallbackTopF = 0.545f,
                fallbackRightF = 0.945f,
                fallbackBottomF = 0.785f,
                preferTooltipBelow = false,
            ),
        ),
    ),
    DAILY_CD(
        id = "daily_cd",
        sceneLabel = "每日推荐",
        accent = Color(0xFFFFAE4E),
        steps = listOf(
            OnboardingStep(
                id = "daily_cd_shelf",
                title = "左右拨动 3D 唱片翻碟",
                detail = "直接左右滑动透明 CD 盒翻阅每日推荐，也可拖动下方刻度尺精准选曲。",
                anchorKey = "daily_cd_shelf",
                cornerRadiusDp = 28f,
                paddingDp = 4f,
                fallbackLeftF = 0.06f,
                fallbackTopF = 0.195f,
                fallbackRightF = 0.94f,
                fallbackBottomF = 0.555f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "daily_cd_list",
                title = "上滑展开完整推荐曲目",
                detail = "从底部向上滑动或轻点小箭头，可切换查看完整的每日推荐歌曲列表。",
                anchorKey = "daily_cd_list",
                cornerRadiusDp = 22f,
                paddingDp = 6f,
                fallbackLeftF = 0.25f,
                fallbackTopF = 0.80f,
                fallbackRightF = 0.75f,
                fallbackBottomF = 0.87f,
                preferTooltipBelow = false,
            ),
        ),
    ),
    PLAYLIST(
        id = "playlist",
        sceneLabel = "歌单页",
        accent = Color(0xFF68D6A4),
        steps = listOf(
            OnboardingStep(
                id = "playlist_top_actions",
                title = "歌单内搜索与歌单管理",
                detail = "点右上角放大镜可展开搜歌单内曲目，点更多圆钮可编辑歌单信息、刷新或管理歌单。",
                anchorKey = "playlist_top_actions",
                cornerRadiusDp = 26f,
                paddingDp = 5f,
                fallbackLeftF = 0.66f,
                fallbackTopF = 0.01f,
                fallbackRightF = 0.96f,
                fallbackBottomF = 0.08f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "playlist_hero_cover",
                title = "长按封面保存高清原图",
                detail = "长按顶部歌单封面图，即可将高清原图直接保存到本地相册。",
                anchorKey = "playlist_cover",
                cornerRadiusDp = 26f,
                paddingDp = 4f,
                fallbackLeftF = 0.16f,
                fallbackTopF = 0.09f,
                fallbackRightF = 0.84f,
                fallbackBottomF = 0.34f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "playlist_batch_edit",
                title = "长按歌曲进入多选管理",
                detail = "长按任意歌曲，即可直接进入多选模式进行批量下载、下一首播放或收藏管理。",
                anchorKey = "playlist_first_song",
                shapeKind = SpotlightShapeKind.ROUNDED_RECT,
                cornerRadiusDp = 20f,
                paddingDp = 4f,
                fallbackLeftF = 0.05f,
                fallbackTopF = 0.42f,
                fallbackRightF = 0.95f,
                fallbackBottomF = 0.51f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "playlist_row_menu",
                title = "歌曲三点菜单同窗展开",
                detail = "点任意歌曲右侧「…」，可在同窗液态玻璃卡片中看评论、下一首播放、收藏或直达歌手与专辑。",
                anchorKey = "playlist_first_song",
                cornerRadiusDp = 20f,
                paddingDp = 4f,
                fallbackLeftF = 0.05f,
                fallbackTopF = 0.42f,
                fallbackRightF = 0.95f,
                fallbackBottomF = 0.51f,
                preferTooltipBelow = true,
            ),
        ),
    ),
    PLAYER(
        id = "player",
        sceneLabel = "播放页",
        accent = Color(0xFFB090FF),
        steps = listOf(
            OnboardingStep(
                id = "player_cover_lyrics",
                title = "轻点封面切换逐字歌词",
                detail = "点击专辑封面可进入全屏逐字歌词并调节字号、译文与时间偏移；下拉页面跟手收回。",
                anchorKey = "player_cover",
                cornerRadiusDp = 28f,
                paddingDp = 4f,
                fallbackLeftF = 0.07f,
                fallbackTopF = 0.06f,
                fallbackRightF = 0.93f,
                fallbackBottomF = 0.48f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "player_queue_reorder",
                title = "播放队列 · 长按拖动排序",
                detail = "点右侧队列图标展开待播列表，在队列中长按任意歌曲上下拖动即可自由调整播放顺序。",
                anchorKey = "player_queue_btn",
                shapeKind = SpotlightShapeKind.CIRCLE,
                paddingDp = 12f,
                fallbackLeftF = 0.82f,
                fallbackTopF = 0.56f,
                fallbackRightF = 0.95f,
                fallbackBottomF = 0.63f,
                preferTooltipBelow = false,
            ),
            OnboardingStep(
                id = "player_immersive_btn",
                title = "一键飞入 3D 粒子舞台",
                detail = "点左下角星月图标直达沉浸粒子舞台；右侧按钮可查看歌曲评论、切换音质与更多操作。",
                anchorKey = "player_immersive",
                shapeKind = SpotlightShapeKind.CIRCLE,
                paddingDp = 8f,
                fallbackLeftF = 0.055f,
                fallbackTopF = 0.878f,
                fallbackRightF = 0.175f,
                fallbackBottomF = 0.945f,
                preferTooltipBelow = false,
            ),
        ),
    ),
    IMMERSIVE(
        id = "immersive",
        sceneLabel = "沉浸舞台",
        accent = Color(0xFF6AD0E0),
        steps = listOf(
            OnboardingStep(
                id = "immersive_particles",
                title = "拨动粒子 · 双击切歌单架",
                detail = "单指在粒子封面上滑动可实时旋转互动；双击舞台可展开或收起 3D 歌单架。",
                anchorKey = "immersive_stage",
                cornerRadiusDp = 28f,
                paddingDp = 4f,
                fallbackLeftF = 0.10f,
                fallbackTopF = 0.14f,
                fallbackRightF = 0.90f,
                fallbackBottomF = 0.53f,
                preferTooltipBelow = true,
            ),
            OnboardingStep(
                id = "immersive_tuning",
                title = "自定义粒子振幅与律动",
                detail = "点底部控制卡右侧「…」，可自由调节粒子振幅、立体纵深与镜头随拍强度；上滑卡片返回播放页。",
                anchorKey = "immersive_controls",
                cornerRadiusDp = 28f,
                paddingDp = 4f,
                fallbackLeftF = 0.052f,
                fallbackTopF = 0.790f,
                fallbackRightF = 0.948f,
                fallbackBottomF = 0.982f,
                preferTooltipBelow = false,
            ),
        ),
    );

    companion object {
        fun isSeen(seenSet: Set<String>, scene: OnboardingScene): Boolean =
            ONBOARDING_SKIP_ALL_TOKEN in seenSet || scene.id in seenSet
    }
}

@HiltViewModel
class OnboardingGuideViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    val seenScenes: StateFlow<Set<String>?> = settingsRepository.seenOnboardingScenes
        .map<Set<String>, Set<String>?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    internal fun markSeen(scene: OnboardingScene) {
        viewModelScope.launch { settingsRepository.markOnboardingSceneSeen(scene.id) }
    }

    fun skipAll() {
        viewModelScope.launch { settingsRepository.skipAllOnboardingScenes() }
    }

    fun resetAll() {
        viewModelScope.launch { settingsRepository.resetOnboardingScenes() }
    }
}

private val TooltipShape = RoundedCornerShape(22.dp)
private val TooltipButtonShape = RoundedCornerShape(14.dp)

/**
 * Interactive spotlight coachmark tour shown once per scene.
 * Highlights the real on-screen control with a cutout spotlight, animated ring,
 * and a directional frosted-glass pointer bubble that morphs smoothly between steps.
 */
@Composable
internal fun OnboardingGuideOverlay(
    scene: OnboardingScene?,
    seenScenes: Set<String>?,
    enabled: Boolean,
    glassColor: Color = Color(0xFF7B8C80),
    onAcknowledge: (OnboardingScene) -> Unit,
    onSkipAll: () -> Unit,
) {
    val candidate = if (enabled && scene != null && seenScenes != null && !OnboardingScene.isSeen(seenScenes, scene)) {
        scene
    } else null

    var settledScene by remember { mutableStateOf<OnboardingScene?>(null) }
    var stepIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(candidate) {
        if (candidate == null) {
            settledScene = null
        } else {
            settledScene = null
            stepIndex = 0
            delay(520L)
            settledScene = candidate
        }
    }

    val shown = settledScene
    var lastRendered by remember { mutableStateOf<OnboardingScene?>(null) }
    if (shown != null) lastRendered = shown
    val displayScene = shown ?: lastRendered ?: return
    if (shown == null) return

    val safeIndex = stepIndex.coerceIn(0, displayScene.steps.lastIndex)
    val step = displayScene.steps[safeIndex]
    val isLastStep = safeIndex >= displayScene.steps.lastIndex
    val anchors = LocalOnboardingAnchors.current
    val density = LocalDensity.current

    val advanceStep: () -> Unit = {
        if (isLastStep) {
            onAcknowledge(displayScene)
        } else {
            stepIndex = safeIndex + 1
        }
    }

    DisposableEffect(anchors, displayScene) {
        anchors.listening = true
        onDispose { anchors.listening = false }
    }
    // Observe layout settlements only while the overlay is visible.
    val anchorTick = anchors.version.intValue

    Popup(
        alignment = Alignment.TopStart,
        onDismissRequest = { onAcknowledge(displayScene) },
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
    var popupOriginOnScreen by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val pos = coords.positionOnScreen()
                    if (kotlin.math.abs(pos.x - popupOriginOnScreen.x) > 0.5f ||
                        kotlin.math.abs(pos.y - popupOriginOnScreen.y) > 0.5f
                    ) {
                        popupOriginOnScreen = pos
                    }
                }
            },
    ) {
        val screenW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val screenH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val statusTopPx = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
        val navBottomPx = with(density) { WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().toPx() }
        val padPx = with(density) { step.paddingDp.dp.toPx() }

        // Resolve live anchor in exact popup-local pixels (screenCoords - popupOrigin).
        fun resolveVisibleAnchor(key: String?): Rect? {
            if (key == null) return null
            val screenRect = anchors.get(key) ?: return null
            val r = screenRect.translate(-popupOriginOnScreen.x, -popupOriginOnScreen.y)
            if (r.width <= 12f || r.height <= 12f) return null
            if (r.right < 20f || r.left > screenW - 20f || r.bottom < 12f || r.top > screenH - 12f) return null
            return r
        }
        val liveRect = remember(anchorTick, step.id, popupOriginOnScreen, screenW, screenH) {
            resolveVisibleAnchor(step.anchorKey) ?: resolveVisibleAnchor(step.fallbackAnchorKey)
        }
        val rawRect = if (liveRect != null) {
            if (step.shapeKind == SpotlightShapeKind.CIRCLE) {
                val diameter = maxOf(liveRect.width, liveRect.height) + padPx * 2f
                val cx = liveRect.center.x.coerceIn(diameter / 2f + 4f, screenW - diameter / 2f - 4f)
                val cy = liveRect.center.y.coerceIn(diameter / 2f + 4f, screenH - diameter / 2f - 4f)
                Rect(cx - diameter / 2f, cy - diameter / 2f, cx + diameter / 2f, cy + diameter / 2f)
            } else {
                Rect(
                    (liveRect.left - padPx).coerceIn(6f, screenW - 24f),
                    (liveRect.top - padPx).coerceIn(6f, screenH - 24f),
                    (liveRect.right + padPx).coerceIn(24f, screenW - 6f),
                    (liveRect.bottom + padPx).coerceIn(24f, screenH - 6f),
                )
            }
        } else {
            val usableH = (screenH - statusTopPx - navBottomPx).coerceAtLeast(1f)
            val r = Rect(
                left = screenW * step.fallbackLeftF,
                top = statusTopPx + usableH * step.fallbackTopF,
                right = screenW * step.fallbackRightF,
                bottom = statusTopPx + usableH * step.fallbackBottomF,
            )
            if (step.shapeKind == SpotlightShapeKind.CIRCLE) {
                val d = minOf(r.width, r.height)
                Rect(r.center.x - d / 2f, r.center.y - d / 2f, r.center.x + d / 2f, r.center.y + d / 2f)
            } else r
        }

        val targetRadiusPx = if (step.shapeKind == SpotlightShapeKind.CIRCLE) {
            maxOf(rawRect.width, rawRect.height) / 2f
        } else {
            with(density) { step.cornerRadiusDp.dp.toPx() }
        }

        val morphSpec = spring<Float>(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
        val animLeft by animateFloatAsState(rawRect.left, morphSpec, label = "spotL")
        val animTop by animateFloatAsState(rawRect.top, morphSpec, label = "spotT")
        val animRight by animateFloatAsState(rawRect.right, morphSpec, label = "spotR")
        val animBottom by animateFloatAsState(rawRect.bottom, morphSpec, label = "spotB")
        val animRadius by animateFloatAsState(targetRadiusPx, morphSpec, label = "spotRad")

        var entered by remember(displayScene) { mutableStateOf(false) }
        LaunchedEffect(displayScene) { entered = true }

        // Smooth optical rainbow halo phase (28ms cadence, matching AccountButtonHalo).
        var haloPhase by remember { mutableFloatStateOf(0.07f) }
        val haloLifecycle = LocalLifecycleOwner.current.lifecycle
        val haloWindowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
        val haloAnimated = haloWindowFocused && com.songguomusic.app.ui.motion.LocalSongMotion.current.animationsEnabled
        LaunchedEffect(displayScene, haloLifecycle, haloAnimated) {
            if (!haloAnimated) return@LaunchedEffect
            haloLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var previous = withFrameNanos { it }
                while (true) {
                    delay(28L)
                    withFrameNanos { now ->
                        val elapsed = now - previous
                        if (elapsed > 0L) {
                            haloPhase = ((haloPhase + elapsed / 6_200_000_000.0) % 1.0).toFloat()
                        }
                        previous = now
                    }
                }
            }
        }
        val haloOptics = if (Build.VERSION.SDK_INT >= 33) {
            remember { runCatching { OnboardingRainbowHaloOptics() }.getOrNull() }
        } else null

        AnimatedVisibility(
            visible = entered,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.fillMaxSize(),
        ) {
            val accent = displayScene.accent
            val horizontalMarginPx = with(density) { 18.dp.toPx() }
            val arrowGapPx = with(density) { 12.dp.toPx() }
            val defaultTooltipHeightPx = with(density) { 172.dp.toPx() }
            var measuredTooltipHeightPx by remember { mutableIntStateOf(0) }
            val tooltipHeightPx = if (measuredTooltipHeightPx > 0) measuredTooltipHeightPx.toFloat() else defaultTooltipHeightPx

            val spaceBelow = screenH - navBottomPx - animBottom
            val spaceAbove = animTop - statusTopPx
            val placeBelow = if (step.preferTooltipBelow) {
                spaceBelow >= tooltipHeightPx + arrowGapPx + 12f
            } else {
                spaceAbove < tooltipHeightPx + arrowGapPx + 12f
            }

            val tooltipY = if (placeBelow) {
                (animBottom + arrowGapPx).coerceAtMost(screenH - navBottomPx - tooltipHeightPx - 12f)
            } else {
                (animTop - arrowGapPx - tooltipHeightPx).coerceAtLeast(statusTopPx + 12f)
            }

            val pointerTargetX = ((animLeft + animRight) * 0.5f)
                .coerceIn(horizontalMarginPx + with(density) { 36.dp.toPx() }, screenW - horizontalMarginPx - with(density) { 36.dp.toPx() })

            // Light adaptive liquid-glass palette derived directly from the app's own glass tokens.
            val glassLayers = remember(glassColor) {
                liquidGlassSurfaceColors(glassColor).map { it.copy(alpha = (it.alpha - 0.10f).coerceIn(0.76f, 0.86f)) }
            }
            val glassBorders = remember(glassColor) { liquidGlassBorderColors(glassColor) }
            val arrowFillColor = remember(glassLayers) { glassLayers.first().copy(alpha = 0.90f) }
            val inkPrimary = Color(0xFF171C22)
            val inkSecondary = Color(0xFF171C22).copy(alpha = 0.74f)
            val inkMuted = Color(0xFF171C22).copy(alpha = 0.50f)
            val labelAccent = remember(accent) { lerp(accent, Color(0xFF1B2330), 0.32f) }
            val rainbowChipBrush = remember { Brush.horizontalGradient(OnboardingRainbowStops) }
            val buttonBgBrush = remember(accent) {
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.76f),
                        lerp(Color.White, accent, 0.24f).copy(alpha = 0.82f),
                    ),
                )
            }
            val buttonBorderBrush = remember(accent) {
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.92f),
                        accent.copy(alpha = 0.52f),
                        Color.White.copy(alpha = 0.65f),
                    ),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = advanceStep,
                    )
                    .testTag("onboarding_guide_${displayScene.id}"),
            ) {
                // 1. Airy translucent scrim with real Clear cutout + animated prismatic rainbow halo
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
                ) {
                    drawRect(Color.Black.copy(alpha = 0.42f))
                    val spotTopLeft = Offset(animLeft, animTop)
                    val spotSize = Size((animRight - animLeft).coerceAtLeast(1f), (animBottom - animTop).coerceAtLeast(1f))
                    val clampedRadius = animRadius.coerceAtMost(minOf(spotSize.width, spotSize.height) * 0.5f)
                    val corner = CornerRadius(clampedRadius, clampedRadius)
                    drawRoundRect(
                        color = Color.Transparent,
                        topLeft = spotTopLeft,
                        size = spotSize,
                        cornerRadius = corner,
                        blendMode = BlendMode.Clear,
                    )
                    if (Build.VERSION.SDK_INT >= 33 && haloOptics != null) {
                        drawOnboardingRainbowHaloOptics(
                            optics = haloOptics,
                            phase = haloPhase,
                            topLeft = spotTopLeft,
                            size = spotSize,
                            cornerRadius = clampedRadius,
                        )
                    } else {
                        drawOnboardingRainbowHaloFallback(
                            phase = haloPhase,
                            topLeft = spotTopLeft,
                            size = spotSize,
                            cornerRadius = clampedRadius,
                        )
                    }
                }

                // 2. Directional pointer arrow + app-style light liquid-glass coachmark card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { measuredTooltipHeightPx = it.height }
                        .offset { IntOffset(0, tooltipY.roundToInt()) }
                        .padding(horizontal = 18.dp),
                ) {
                    if (placeBelow) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp),
                        ) {
                            val localX = (pointerTargetX - horizontalMarginPx)
                                .coerceIn(26.dp.toPx(), size.width - 26.dp.toPx())
                            val halfW = 10.dp.toPx()
                            val path = Path().apply {
                                moveTo(localX, 0f)
                                lineTo(localX - halfW, size.height)
                                lineTo(localX + halfW, size.height)
                                close()
                            }
                            drawPath(path, arrowFillColor)
                            drawLine(
                                color = Color.White.copy(alpha = 0.88f),
                                start = Offset(localX, 0f),
                                end = Offset(localX - halfW, size.height),
                                strokeWidth = 1.2.dp.toPx(),
                            )
                            drawLine(
                                color = Color.White.copy(alpha = 0.88f),
                                start = Offset(localX, 0f),
                                end = Offset(localX + halfW, size.height),
                                strokeWidth = 1.2.dp.toPx(),
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .shadow(
                                elevation = 18.dp,
                                shape = TooltipShape,
                                ambientColor = Color.Black.copy(alpha = 0.22f),
                                spotColor = Color.Black.copy(alpha = 0.28f),
                            )
                            .clip(TooltipShape)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                    ) {
                        // Real Backdrop liquid-glass refraction layer matching the app's playback/dialog cards
                        PlaybackGlassBackground(
                            shape = TooltipShape,
                            modifier = Modifier.matchParentSize(),
                            glassColor = glassColor,
                            readingSurface = true,
                            readingSurfaceBlurDp = 12f,
                            preserveBackdropColor = true,
                        )
                        // Light translucent warm-pearl glaze + specular top sheen + frosted rim
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(Brush.linearGradient(glassLayers), TooltipShape)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.46f),
                                            Color.White.copy(alpha = 0.12f),
                                            Color.Transparent,
                                        ),
                                    ),
                                    TooltipShape,
                                )
                                .border(1.2.dp, Brush.linearGradient(glassBorders), TooltipShape),
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 15.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(rainbowChipBrush),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "${displayScene.sceneLabel}引导 · ${safeIndex + 1}/${displayScene.steps.size}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = labelAccent,
                                    )
                                }
                                Text(
                                    text = "全部跳过",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = inkMuted,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(role = Role.Button, onClick = onSkipAll)
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                        .testTag("onboarding_skip_all"),
                                )
                            }

                            Spacer(Modifier.height(8.dp))

                            AnimatedContent(
                                targetState = step,
                                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                                label = "onboardingStepContent",
                            ) { curStep ->
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text(
                                        text = curStep.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkPrimary,
                                    )
                                    Text(
                                        text = curStep.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = inkSecondary,
                                    )
                                }
                            }

                            Spacer(Modifier.height(13.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    displayScene.steps.indices.forEach { i ->
                                        Box(
                                            Modifier
                                                .height(6.dp)
                                                .width(if (i == safeIndex) 20.dp else 6.dp)
                                                .clip(CircleShape)
                                                .then(
                                                    if (i == safeIndex) Modifier.background(rainbowChipBrush)
                                                    else Modifier.background(inkPrimary.copy(alpha = 0.18f)),
                                                ),
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(TooltipButtonShape)
                                        .background(buttonBgBrush, TooltipButtonShape)
                                        .border(1.dp, buttonBorderBrush, TooltipButtonShape)
                                        .clickable(role = Role.Button, onClick = advanceStep)
                                        .padding(horizontal = 18.dp, vertical = 7.dp)
                                        .testTag("onboarding_ack_${displayScene.id}"),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (isLastStep) "知道了" else "下一步",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = inkPrimary,
                                    )
                                }
                            }
                        }
                    }

                    if (!placeBelow) {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp),
                        ) {
                            val localX = (pointerTargetX - horizontalMarginPx)
                                .coerceIn(26.dp.toPx(), size.width - 26.dp.toPx())
                            val halfW = 10.dp.toPx()
                            val path = Path().apply {
                                moveTo(localX, size.height)
                                lineTo(localX - halfW, 0f)
                                lineTo(localX + halfW, 0f)
                                close()
                            }
                            drawPath(path, arrowFillColor)
                            drawLine(
                                color = Color.White.copy(alpha = 0.88f),
                                start = Offset(localX, size.height),
                                end = Offset(localX - halfW, 0f),
                                strokeWidth = 1.2.dp.toPx(),
                            )
                            drawLine(
                                color = Color.White.copy(alpha = 0.88f),
                                start = Offset(localX, size.height),
                                end = Offset(localX + halfW, 0f),
                                strokeWidth = 1.2.dp.toPx(),
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

private val OnboardingRainbowStops = listOf(
    Color(0xFFFF6B8B),
    Color(0xFFFFB454),
    Color(0xFF7BE8A4),
    Color(0xFF5ED4FF),
    Color(0xFFA08BFF),
    Color(0xFFFF6B8B),
)

@RequiresApi(33)
private fun DrawScope.drawOnboardingRainbowHaloOptics(
    optics: OnboardingRainbowHaloOptics,
    phase: Float,
    topLeft: Offset,
    size: Size,
    cornerRadius: Float,
) {
    val outsetPx = 11.dp.toPx()
    val halfW = size.width * 0.5f
    val halfH = size.height * 0.5f
    val centerX = topLeft.x + halfW
    val centerY = topLeft.y + halfH
    translate(centerX, centerY) {
        optics.update(halfW, halfH, cornerRadius, 1.dp.toPx(), phase)
        drawRect(
            brush = optics.brush,
            topLeft = Offset(-(halfW + outsetPx), -(halfH + outsetPx)),
            size = Size((halfW + outsetPx) * 2f, (halfH + outsetPx) * 2f),
        )
    }
}

private fun DrawScope.drawOnboardingRainbowHaloFallback(
    phase: Float,
    topLeft: Offset,
    size: Size,
    cornerRadius: Float,
) {
    val center = Offset(topLeft.x + size.width * 0.5f, topLeft.y + size.height * 0.5f)
    val sweepBrush = Brush.sweepGradient(OnboardingRainbowStops, center = center)
    val corner = CornerRadius(cornerRadius, cornerRadius)
    rotate(degrees = phase * 360f, pivot = center) {
        drawRoundRect(
            brush = sweepBrush,
            topLeft = Offset(topLeft.x - 2.dp.toPx(), topLeft.y - 2.dp.toPx()),
            size = Size(size.width + 4.dp.toPx(), size.height + 4.dp.toPx()),
            cornerRadius = CornerRadius(cornerRadius + 2.dp.toPx(), cornerRadius + 2.dp.toPx()),
            style = Stroke(width = 6.dp.toPx()),
            alpha = 0.34f,
        )
        drawRoundRect(
            brush = sweepBrush,
            topLeft = topLeft,
            size = size,
            cornerRadius = corner,
            style = Stroke(width = 2.4.dp.toPx()),
            alpha = 0.96f,
        )
    }
    drawRoundRect(
        color = Color.White.copy(alpha = 0.72f),
        topLeft = topLeft,
        size = size,
        cornerRadius = corner,
        style = Stroke(width = 0.9.dp.toPx()),
    )
}

@RequiresApi(33)
private class OnboardingRainbowHaloOptics {
    private val shader = RuntimeShader(OnboardingRainbowHaloShader)
    val brush = ShaderBrush(shader)

    fun update(halfW: Float, halfH: Float, cornerRadius: Float, pixelsPerDp: Float, phase: Float) {
        shader.setFloatUniform("halfSize", halfW, halfH)
        shader.setFloatUniform("cornerRadius", cornerRadius)
        shader.setFloatUniform("pixelsPerDp", pixelsPerDp)
        shader.setFloatUniform("phase", phase)
    }
}

// Rounded-box SDF optical rainbow halo modeled directly after AccountButtonHaloShader:
// smoothly wraps both rounded rectangles and circles with prismatic fringe + specular arcs.
private const val OnboardingRainbowHaloShader = """
    uniform float2 halfSize;
    uniform float cornerRadius;
    uniform float pixelsPerDp;
    uniform float phase;

    half4 main(float2 p) {
        float2 inner = max(halfSize - float2(cornerRadius), float2(0.0));
        float2 q = abs(p) - inner;
        float distPx = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - cornerRadius;
        float across = distPx / pixelsPerDp;
        float d = abs(across);
        if (d > 10.5) return half4(0.0);
        float angle = atan(p.y, p.x);
        float time = phase * 6.2831853;
        float sweep = angle - time - 0.30 * sin(2.0 * time);
        float reflection = pow(0.5 + 0.5 * cos(sweep), 2.1 + 0.65 * sin(time * 2.0));
        float returning = pow(0.5 + 0.5 * cos(angle - time + 3.0 + 0.45 * sin(3.0 * time)), 3.4);
        float light = clamp(0.86 * reflection + 0.74 * returning, 0.0, 1.0);
        float fringe = angle * 3.0 - 2.0 * time + 0.95 * sin(2.0 * angle + time)
            + 0.28 * sin(5.0 * angle - 3.0 * time) + 0.48 * clamp(across, -3.0, 3.0);
        float3 wave = 0.5 + 0.5 * cos(fringe + float3(0.0, -2.0943951, 2.0943951));
        float3 rainbow = clamp(wave * 1.48 - 0.22, 0.0, 1.0);
        float specular = smoothstep(0.42, 0.88, light) * (0.82 + 0.14 * cos(sweep * 3.0));
        float white = specular * (1.0 - smoothstep(0.25, 1.65, d));
        float3 color = mix(rainbow, float3(1.0, 0.985, 0.95), white * 0.85);
        float core = 1.0 - smoothstep(0.45, 1.65, d);
        float shoulder = exp(-0.28 * d * d);
        float glow = exp(-0.048 * d * d);
        float alpha = clamp(core * (0.45 + 0.55 * light)
            + shoulder * (0.14 + 0.26 * light) + glow * (0.04 + 0.22 * light), 0.0, 1.0);
        return half4(color * alpha, alpha);
    }
"""
