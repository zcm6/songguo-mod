package com.songguomusic.app.ui.screens.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.SwitchDefaults
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalGlassMenuExit
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.GlassInPlaceBackGesture
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SettingsReferenceGlassSecondaryInk
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.captureGlassBackdrop
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.glass.rememberDemoGlassShape
import com.songguomusic.app.ui.motion.SettingsCardSourceKey
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.update.rememberUpdateBackupActionsContent
import com.songguomusic.app.update.UpdateVersionCheckCard
import com.songguomusic.app.update.UpdateViewModel
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.AnimationSpeed
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.data.prefs.DEFAULT_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.DEFAULT_FUSION_CACHE_LIMIT_MB
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.data.prefs.FUSION_CACHE_LIMITS_MB
import com.songguomusic.app.data.prefs.MAX_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.MIN_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.displayMaxRefreshRateHz
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.formatAudioDecoderStatus
import com.songguomusic.app.data.prefs.DEFAULT_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.prefs.FontColorPreference
import com.songguomusic.app.data.prefs.MAX_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.remote.PrivatePlaybackAccounts
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.plugins.PluginManagementSection
import com.songguomusic.app.ui.screens.plugins.PluginManagementViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

/** Live captured backdrop of the Settings glass card so nested buttons match Home MiniPlayer. */
internal val LocalSettingsCardBackdrop = staticCompositionLocalOf<CoverBackdrop?> { null }

internal data class ListeningCalendarSourceSettings(
    val names: Map<String, String>,
    val excludedSources: Set<String>,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val privateAccounts: PrivatePlaybackAccounts,
    playerController: PlayerController,
    records: ListeningRecordRepository,
    plugins: MusicPluginRepository,
) : ViewModel() {
    val animationSpeed: StateFlow<AnimationSpeed?> = settingsRepository.animationSpeed
        .map<AnimationSpeed, AnimationSpeed?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    fun setAnimationSpeed(speed: AnimationSpeed) {
        viewModelScope.launch { settingsRepository.setAnimationSpeed(speed) }
    }

    internal val displayRefreshRatePreference: StateFlow<DisplayRefreshRatePreference?> =
        settingsRepository.displayRefreshRatePreference
            .map<DisplayRefreshRatePreference, DisplayRefreshRatePreference?> { it }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    internal fun setDisplayRefreshRatePreference(value: DisplayRefreshRatePreference) {
        viewModelScope.launch { settingsRepository.setDisplayRefreshRatePreference(value) }
    }

    val fontColor: StateFlow<FontColorPreference?> = settingsRepository.fontColor
        .map<FontColorPreference, FontColorPreference?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    fun setFontColor(preference: FontColorPreference) {
        viewModelScope.launch { settingsRepository.setFontColor(preference) }
    }

    val privatePlaybackEnabled = settingsRepository.privatePlaybackAccountEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val privatePlaybackSources: StateFlow<Set<MusicSource>> = privateAccounts.configuredSourcesFlow
    fun setPrivatePlaybackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPrivatePlaybackAccountEnabled(enabled && privatePlaybackSources.value.isNotEmpty())
        }
    }
    val playbackInterruptionSettings = settingsRepository.playbackInterruptionSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), PlaybackInterruptionSettings())

    fun setResumeAfterInterruption(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setResumeAfterInterruption(enabled) }
    }

    fun setAllowConcurrentPlayback(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAllowConcurrentPlayback(enabled) }
    }

    val neighborPrefetchCount: StateFlow<Int> = settingsRepository.neighborPrefetchCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_NEIGHBOR_PREFETCH_COUNT)

    fun setNeighborPrefetchCount(value: Int) {
        viewModelScope.launch { settingsRepository.setNeighborPrefetchCount(value) }
    }

    internal val audioDecoderPreference = playerController.audioDecoderPreference
    internal val activeAudioDecoder = playerController.activeAudioDecoder
    val isPlaying = playerController.isPlaying

    internal fun setAudioDecoderPreference(value: AudioDecoderPreference) {
        viewModelScope.launch { settingsRepository.setAudioDecoderPreference(value) }
    }

    internal val audioTransitionMode: StateFlow<AudioTransitionMode?> = settingsRepository.audioTransitionMode
        .map<AudioTransitionMode, AudioTransitionMode?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    internal fun setAudioTransitionMode(mode: AudioTransitionMode) {
        viewModelScope.launch { settingsRepository.setAudioTransitionMode(mode) }
    }

    internal val crossfadeDurationSeconds: StateFlow<Int> = settingsRepository.crossfadeDurationSeconds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_CROSSFADE_DURATION_SECONDS)

    fun setCrossfadeDurationSeconds(seconds: Int) {
        viewModelScope.launch { settingsRepository.setCrossfadeDurationSeconds(seconds) }
    }

    internal val fusionCacheLimitMb = settingsRepository.fusionCacheLimitMb
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DEFAULT_FUSION_CACHE_LIMIT_MB)

    fun setFusionCacheLimitMb(limitMb: Int) {
        viewModelScope.launch { settingsRepository.setFusionCacheLimitMb(limitMb) }
    }

    val audioFadeEnabled: StateFlow<Boolean> = settingsRepository.audioFadeEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    fun setAudioFadeEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAudioFadeEnabled(enabled) }
    }

    val autoAdaptQualityByNetwork: StateFlow<Boolean> = settingsRepository.autoAdaptQualityByNetwork
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    fun setAutoAdaptQualityByNetwork(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoAdaptQualityByNetwork(enabled) }
    }

    val autoSkipVipSongs: StateFlow<Boolean> = settingsRepository.autoSkipVipSongs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)

    fun setAutoSkipVipSongs(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoSkipVipSongs(enabled) }
    }

    val onlyLoggedInSearchSources: StateFlow<Boolean> = settingsRepository.onlyLoggedInSearchSources
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    fun setOnlyLoggedInSearchSources(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setOnlyLoggedInSearchSources(enabled) }
    }

    fun resetOnboardingGuides() {
        viewModelScope.launch { settingsRepository.resetOnboardingScenes() }
    }

    val archiveIncludeShortPreviews: StateFlow<Boolean> = settingsRepository.archiveIncludeShortPreviews
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    fun setArchiveIncludeShortPreviews(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setArchiveIncludeShortPreviews(enabled) }
    }

    internal val listeningCalendarSources: Flow<ListeningCalendarSourceSettings?> = combine(
        settingsRepository.listeningCalendarExcludedSources,
        records.observeRecordedPluginSources(),
        plugins.store.plugins.onStart {
            try {
                plugins.initialize()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The stored selection and history are still usable if the plugin registry cannot load.
            }
        },
    ) { excludedSources, recordedPluginSources, installedPlugins ->
        val installedNames = installedPlugins.associate { "PLUGIN:${it.manifest.id}" to it.manifest.name }
        val pluginSources = (recordedPluginSources + installedNames.keys + excludedSources)
            .filter { it.startsWith("PLUGIN:") }
            .sorted()
        val names = buildMap {
            MusicSource.entries.filter { it != MusicSource.PLUGIN }.forEach { put(it.name, it.displayName) }
            pluginSources.forEach { source ->
                val name = installedNames[source]?.takeIf(String::isNotBlank) ?: source.removePrefix("PLUGIN:")
                put(source, if (name.isBlank()) "插件" else "${name}（插件）")
            }
        }
        ListeningCalendarSourceSettings(names, excludedSources)
    }

    fun setListeningCalendarSourceIncluded(source: String, included: Boolean) {
        viewModelScope.launch { settingsRepository.setListeningCalendarSourceIncluded(source, included) }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun SettingsScreen(
    updateViewModel: UpdateViewModel,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: SettingsViewModel = hiltViewModel(),
    onDismiss: () -> Unit,
    onTopWindowReady: (Boolean) -> Unit = {},
    inputHandoff: com.songguomusic.app.ui.components.GlassPanelInputHandoff? = null,
    entryHandoff: com.songguomusic.app.ui.motion.SurfaceHandoff? = null,
    exitTransferTarget: com.songguomusic.app.ui.components.GlassPanelExitTransferTarget? = null,
    reopenInputAllowed: Boolean = true,
    topLevelPage: Boolean = false,
    pageActive: Boolean = true,
    pageRetained: Boolean = pageActive,
    contentBottomPadding: Dp = 176.dp,
    collapsedBottomPadding: Dp? = null,
    browseBottomPadding: (() -> Dp)? = null,
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    topLevelOverviewIdle: MutableState<State<Boolean>?>? = null,
    onOpenDownloads: () -> Unit = {},
    debugOpenCategory: SettingsCategory? = null,
    debugOpenCategoryToken: Int = 0,
    debugOpenDedicatedLoginToken: Int = 0,
    debugDedicatedAction: DedicatedDebugAction? = null,
    debugDedicatedActionToken: Int = 0,
) {
    val context = LocalContext.current
    val rootCardSlot = LocalRootCardSlotBridge.current.takeUnless { topLevelPage }
    val rootCardInteractive = if (topLevelPage) pageActive else rootCardSlot?.active != false
    // Reuse the live ViewRoot instead of starting a second renderer for each opening.
    val settingsOverlayHost = if (topLevelPage) null else rememberGlassDialogSiblingOverlayHost()
    val activeGlassColor = remember { mutableStateOf(playbackGlassColor) }
    if (rootCardInteractive) {
        activeGlassColor.value = playbackGlassColor
    }
    var wasInteractive by remember { mutableStateOf(rootCardInteractive) }
    val animatePalette = rootCardInteractive && wasInteractive
    SideEffect { wasInteractive = rootCardInteractive }
    val palette = animateListeningCardPalette(
        target = remember(activeGlassColor.value) { deriveAmbientCollectionPalette(activeGlassColor.value) },
        animate = animatePalette,
    )
    val glassShape = RoundedCornerShape(22.dp)
    val updateButtonContainerColor = palette.accent.copy(alpha = 0.14f)
    val updateButtonBorderColor = palette.accentMuted.copy(alpha = 0.50f)
    // These labels are captured outside the Dialog, so match its material explicitly.
    val downloadsInk = SettingsReferenceGlassInk
    val downloadsMuted = SettingsReferenceGlassSecondaryInk

    val expansion = rememberSettingsCategoryExpansion()
    val category = expansion.category
    val pluginViewModel: PluginManagementViewModel = hiltViewModel(key = "settings-plugin-management")
    val pluginState by pluginViewModel.state.collectAsStateWithLifecycle()
    val pluginOwnsBack = category == SettingsCategory.PLUGINS && pluginState.canGoBack
    val navigateSettingsBack = {
        if (pluginOwnsBack) pluginViewModel.back() else expansion.close()
    }
    val appearancePrepared = rememberSettingsCategoryVisited(category == SettingsCategory.APPEARANCE)
    val dedicatedPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.DEDICATED_SOURCE_DOWNLOAD)
    val listeningPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.LISTENING)
    val backupPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.BACKUP)
    val updatesPrepared = rememberSettingsCategoryVisited(category == SettingsCategory.UPDATES)
    LaunchedEffect(debugOpenCategoryToken, debugOpenCategory, pageActive) {
        if (debugOpenCategoryToken > 0 && debugOpenCategory != null && pageActive) {
            expansion.open(debugOpenCategory)
        }
    }
    var readyCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    val categoryListScroll = remember { ScrollState(0) }
    val topLevelPageScroll = remember { ScrollState(0) }
    if (topLevelPage && topLevelOverviewIdle != null) {
        val active = rememberUpdatedState(pageActive)
        val overviewIdle = remember(expansion, topLevelPageScroll) {
            derivedStateOf {
                active.value && (expansion.progress == 0f || expansion.progress == 1f) &&
                    !expansion.isDragging && !expansion.isBackPreview && !topLevelPageScroll.isScrollInProgress
            }
        }
        DisposableEffect(topLevelOverviewIdle, overviewIdle) {
            topLevelOverviewIdle.value = overviewIdle
            onDispose {
                if (topLevelOverviewIdle.value === overviewIdle) topLevelOverviewIdle.value = null
            }
        }
    }
    LaunchedEffect(topLevelPage, pageRetained) {
        if (topLevelPage && !pageRetained) {
            expansion.reset()
            pluginViewModel.resetNavigation()
            categoryListScroll.scrollTo(0)
            topLevelPageScroll.scrollTo(0)
        }
    }
    LaunchedEffect(topLevelPage, category) {
        if (topLevelPage && category != null && topLevelPageScroll.value > 0) {
            topLevelPageScroll.scrollTo(0)
        }
    }
    SettingsScrollAtTop(
        scroll = if (topLevelPage) topLevelPageScroll else categoryListScroll,
        enabled = topLevelPage && pageActive,
        onChanged = onScrollAtTopChanged,
    )
    DisposableEffect(Unit) { onDispose { onTopWindowReady(false) } }
    Box(Modifier.fillMaxSize().then(if (topLevelPage) Modifier else Modifier.zIndex(100f))) {
        // Prepare a category only when first visited. Once prepared, its controllers and
        // result registrations stay at page scope even when the detail returns to the menu.
        val appearanceDialogsAllowed = rootCardInteractive && expansion.isDetailInteractive &&
            category == SettingsCategory.APPEARANCE && readyCategory == category
        val homeBackgroundContent: @Composable () -> Unit = if (appearancePrepared) rememberHomeBackgroundSectionContent(
            updateButtonContainerColor, updateButtonBorderColor,
            showDialogs = appearanceDialogsAllowed)
            else ({})
        val fontColorContent: @Composable () -> Unit = if (appearancePrepared) {
            val fontColor by viewModel.fontColor.collectAsStateWithLifecycle()
            rememberFontColorSectionContent(
                preference = fontColor,
                onChange = viewModel::setFontColor,
                glassColor = palette.accent,
                buttonContainerColor = updateButtonContainerColor,
                buttonBorderColor = updateButtonBorderColor,
                showDialogs = appearanceDialogsAllowed,
            )
        } else ({})
        val animationSpeedContent: @Composable () -> Unit = if (appearancePrepared) {
            val savedAnimationSpeed by viewModel.animationSpeed.collectAsStateWithLifecycle()
            val animationSpeed = savedAnimationSpeed ?: AnimationSpeed.entries.first {
                it.multiplier == LocalSongMotion.current.normalizedAnimationSpeed
            }
            rememberAnimationSpeedSettingContent(
                animationSpeed, viewModel::setAnimationSpeed, appearanceDialogsAllowed)
        } else ({})
        val dedicatedDialogsAllowed = rootCardInteractive && expansion.isDetailInteractive &&
            category == SettingsCategory.DEDICATED_SOURCE_DOWNLOAD && readyCategory == category
        val playbackSourceAndDownload = if (dedicatedPrepared) rememberPlaybackSourceAndDownloadSections(
            palette = palette,
            buttonContainerColor = updateButtonContainerColor,
            buttonBorderColor = updateButtonBorderColor,
            showDialogs = dedicatedDialogsAllowed,
            onOpenDownloads = onOpenDownloads,
            debugOpenLoginToken = debugOpenDedicatedLoginToken,
            debugDedicatedAction = debugDedicatedAction,
            debugDedicatedActionToken = debugDedicatedActionToken,
        ) else null
        val listeningRecordContent: @Composable () -> Unit = if (listeningPrepared) rememberListeningRecordSectionContent(
            palette, updateButtonContainerColor, updateButtonBorderColor)
            else ({})
        val dataBackupContent: @Composable () -> Unit = if (backupPrepared) rememberDataBackupSectionContent(
            updateButtonContainerColor, updateButtonBorderColor,
            showDialogs = rootCardInteractive && expansion.isDetailInteractive && category == SettingsCategory.BACKUP && readyCategory == category)
            else ({})
        val backupDownloadsContent: @Composable () -> Unit = if (updatesPrepared) rememberUpdateBackupActionsContent(
            modifier = Modifier.fillMaxWidth().settingsDetailSurface(glassShape)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            ink = downloadsInk, muted = downloadsMuted,
            buttonContainerColor = updateButtonContainerColor,
            buttonBorderColor = updateButtonBorderColor)
            else ({})
        val windowOverlay: @Composable BoxScope.() -> Unit = {
            DisposableEffect(category, rootCardInteractive) {
                val activeCategory = category
                if (rootCardInteractive) readyCategory = activeCategory
                onTopWindowReady(rootCardInteractive)
                onDispose { if (readyCategory == activeCategory) readyCategory = null }
            }
        }
        val settingsContent: @Composable () -> Unit = {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            val outerPanel = com.songguomusic.app.ui.components.LocalGlassPanelMotion.current
            val liveCategoryInputAllowed = {
                (!topLevelPage || pageActive) && rootCardSlot?.active != false &&
                    reopenInputAllowed && inputHandoff?.returningToBrowse != true &&
                    outerPanel?.closing != true && outerPanel?.parentBackGestureActive != true
            }
            val categoryInputAllowed = liveCategoryInputAllowed()
            SideEffect { expansion.updateLiveInputAllowed(liveCategoryInputAllowed) }
            val dialogMaxHeight = (LocalConfiguration.current.screenHeightDp.dp - 200.dp).coerceIn(540.dp, 680.dp)
            val menuReservePx = with(LocalDensity.current) {
                collapsedBottomPadding?.let { (contentBottomPadding - it).coerceAtLeast(0.dp).roundToPx() } ?: 0
            }
            SettingsCategoryExpansion(expansion, if (topLevelPage) Modifier.fillMaxWidth()
                else Modifier.fillMaxWidth().heightIn(min = 440.dp, max = dialogMaxHeight),
                inputEnabled = categoryInputAllowed, returnDragEnabled = !pluginOwnsBack,
                wrapDetailHeight = topLevelPage, menuMaxBottomReservePx = if (topLevelPage) 0 else menuReservePx, menu = {
            Column(Modifier.fillMaxWidth()
                .semantics { testTagsAsResourceId = true }
                .then(if (topLevelPage) Modifier else Modifier.verticalScroll(categoryListScroll))
                .testTag("settings_card")
                .padding(vertical = 8.dp)) {
                SettingsCategoryMenu(onRowPositioned = expansion::recordRow) {
                    if (liveCategoryInputAllowed()) expansion.open(it)
                }
            }
            }, detail = { selectedCategory ->
            CompositionLocalProvider(LocalSettingsDetailStyle provides true) {
            key(selectedCategory) {
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }) {
        if (selectedCategory == SettingsCategory.PLUGINS) {
            PluginManagementSection(pluginViewModel, Modifier.fillMaxWidth(),
                showDialogs = rootCardInteractive && expansion.isDetailInteractive && readyCategory == category,
                nestedInScrollContainer = topLevelPage)
        } else Column(
            modifier = Modifier.fillMaxWidth()
                .then(if (topLevelPage) Modifier else Modifier.heightIn(max = dialogMaxHeight).verticalScroll(scroll))
                .testTag("settings_scroll_${selectedCategory.name}")
                .padding(vertical = 8.dp),
        ) {
            if (selectedCategory == SettingsCategory.DEDICATED_SOURCE_DOWNLOAD) {
                settingsSection(selectedCategory, "dedicated-netease-source", 12.dp) {
                    playbackSourceAndDownload?.dedicatedSourceCard?.invoke()
                }
                settingsSection(selectedCategory, "song-download", 0.dp) {
                    playbackSourceAndDownload?.songDownloadCard?.invoke()
                }
            }
            if (selectedCategory == SettingsCategory.APPEARANCE) {
                SettingsSubgroupHeader("视觉外观", first = true)
                settingsSection(selectedCategory, "home-background", 12.dp) {
                    homeBackgroundContent()
                }
                settingsSection(selectedCategory, "font-color", 12.dp) {
                    fontColorContent()
                }
                SettingsSubgroupHeader("流畅与动效")
                settingsSection(selectedCategory, "refresh-rate", 12.dp) {
                    val refreshMode by viewModel.displayRefreshRatePreference.collectAsStateWithLifecycle()
                    val view = androidx.compose.ui.platform.LocalView.current
                    val maxHz = remember(view) { displayMaxRefreshRateHz(view) }
                    val effectiveMode = refreshMode ?: DisplayRefreshRatePreference.FOLLOW_DISPLAY
                    val description = when (effectiveMode) {
                        DisplayRefreshRatePreference.FOLLOW_DISPLAY -> "最高 ${maxHz} fps"
                        DisplayRefreshRatePreference.LOCKED_HIGH -> "锁定 ${maxHz} fps"
                        DisplayRefreshRatePreference.POWER_SAVING_60 -> "上限 60 fps"
                    }
                    PlaybackChoiceSetting(
                        title = "画面帧率",
                        tag = "settings_display_refresh_rate",
                        value = effectiveMode,
                        options = DisplayRefreshRatePreference.entries,
                        label = { it.label },
                        optionId = { it.storedValue },
                        description = description,
                        enabled = refreshMode != null && rootCardInteractive && expansion.isDetailInteractive && readyCategory == category,
                        onSelect = viewModel::setDisplayRefreshRatePreference,
                    )
                }
                settingsSection(selectedCategory, "animation-speed", 12.dp) {
                    animationSpeedContent()
                }
            }
            if (selectedCategory == SettingsCategory.PLAYBACK) {
                val playbackSettings by viewModel.playbackInterruptionSettings.collectAsStateWithLifecycle()
                val detailEnabled = rootCardInteractive && expansion.isDetailInteractive && readyCategory == category
                SettingsSubgroupHeader("音频与过渡", first = true)
                settingsSection(selectedCategory, "audio-fade", 12.dp) {
                    val transitionMode by viewModel.audioTransitionMode.collectAsStateWithLifecycle()
                    val selectedTransition = transitionMode ?: AudioTransitionMode.CROSSFADE
                    val transitionDescription = when (selectedTransition) {
                        AudioTransitionMode.OFF -> null
                        AudioTransitionMode.CROSSFADE -> "切歌重叠，暂停与播放渐强渐弱"
                        AudioTransitionMode.SMART -> "本地和网易云开播后提前准备下一首的混音，其他情况沿用交叉"
                    }
                    PlaybackChoiceSetting(
                        title = "音乐过渡",
                        tag = "settings_audio_transition_mode",
                        value = selectedTransition,
                        options = AudioTransitionMode.entries,
                        label = { it.label },
                        optionId = { it.storedValue },
                        description = transitionDescription,
                        enabled = transitionMode != null && detailEnabled,
                        onSelect = viewModel::setAudioTransitionMode,
                    )
                }
                val currentTransition by viewModel.audioTransitionMode.collectAsStateWithLifecycle()
                if ((currentTransition ?: AudioTransitionMode.CROSSFADE) == AudioTransitionMode.CROSSFADE) {
                    settingsSection(selectedCategory, "audio-crossfade-duration", 12.dp) {
                        val crossfadeSec by viewModel.crossfadeDurationSeconds.collectAsStateWithLifecycle()
                        PlaybackChoiceSetting(
                            title = "交叉时长",
                            tag = "settings_audio_crossfade_duration",
                            value = crossfadeSec,
                            options = (MIN_CROSSFADE_DURATION_SECONDS..MAX_CROSSFADE_DURATION_SECONDS).toList(),
                            label = { "${it} 秒" },
                            optionId = Int::toString,
                            enabled = detailEnabled,
                            onSelect = viewModel::setCrossfadeDurationSeconds,
                        )
                    }
                } else if (currentTransition == AudioTransitionMode.SMART) {
                    settingsSection(selectedCategory, "fusion-cache-limit", 12.dp) {
                        val limitMb by viewModel.fusionCacheLimitMb.collectAsStateWithLifecycle()
                        PlaybackChoiceSetting(
                            title = "混音缓存上限",
                            tag = "settings_fusion_cache_limit",
                            value = limitMb,
                            options = FUSION_CACHE_LIMITS_MB,
                            label = { if (it == 0) "关闭" else "$it MB" },
                            optionId = Int::toString,
                            description = "只缓存交接片段。关闭后清除缓存，仍可智能混音",
                            enabled = detailEnabled,
                            menuWidthDp = 136.dp,
                            onSelect = viewModel::setFusionCacheLimitMb,
                        )
                    }
                }
                settingsSection(selectedCategory, "audio-decoder", 12.dp) {
                    val mode by viewModel.audioDecoderPreference.collectAsStateWithLifecycle()
                    val decoder by viewModel.activeAudioDecoder.collectAsStateWithLifecycle()
                    val playing by viewModel.isPlaying.collectAsStateWithLifecycle()
                    val selectedMode = mode ?: AudioDecoderPreference.SYSTEM
                    val decoderDescription = formatAudioDecoderStatus(selectedMode, decoder, playing)
                    PlaybackChoiceSetting(
                        title = "音频解码",
                        tag = "settings_audio_decoder",
                        value = selectedMode,
                        options = AudioDecoderPreference.entries,
                        label = { it.label },
                        optionId = { it.storedValue },
                        description = decoderDescription,
                        enabled = mode != null && detailEnabled,
                        onSelect = viewModel::setAudioDecoderPreference,
                    )
                }
                settingsSection(selectedCategory, "auto-adapt-quality", 12.dp) {
                    val autoAdaptQuality by viewModel.autoAdaptQualityByNetwork.collectAsStateWithLifecycle()
                    PlaybackSettingSwitch(
                        title = "根据网络自动调节音质",
                        checked = autoAdaptQuality,
                        tag = "settings_auto_adapt_quality_by_network",
                        palette = palette,
                        onChange = viewModel::setAutoAdaptQualityByNetwork,
                    )
                }
                SettingsSubgroupHeader("焦点与后台")
                settingsSection(selectedCategory, "resume-after-interruption", 12.dp) {
                    PlaybackSettingSwitch(
                        title = "打断后自动续播",
                        checked = playbackSettings.resumeAfterInterruption,
                        tag = "settings_resume_after_interruption",
                        palette = palette,
                        onChange = viewModel::setResumeAfterInterruption,
                    )
                }
                settingsSection(selectedCategory, "concurrent-playback", 12.dp) {
                    PlaybackSettingSwitch(
                        title = "允许与其他应用同时播放",
                        checked = playbackSettings.allowConcurrentPlayback,
                        tag = "settings_concurrent_playback",
                        palette = palette,
                        onChange = viewModel::setAllowConcurrentPlayback,
                    )
                }
                settingsSection(selectedCategory, "background-playback", 12.dp) {
                    Box(
                        Modifier.fillMaxWidth().settingsDetailSurface(glassShape)
                            .testTag("settings_background_playback")
                            .clickable(role = Role.Button) {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${context.packageName}")))
                            }
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                    ) {
                        Text("后台运行设置 ›", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    }
                }
                SettingsSubgroupHeader("队列与搜索")
                settingsSection(selectedCategory, "neighbor-prefetch", 12.dp) {
                    val count by viewModel.neighborPrefetchCount.collectAsStateWithLifecycle()
                    PlaybackChoiceSetting(
                        title = "相邻歌曲预加载", tag = "settings_player_artwork_prefetch", value = count,
                        options = (0..MAX_NEIGHBOR_PREFETCH_COUNT).toList(), label = ::neighborPrefetchLabel,
                        optionId = Int::toString, stateLabel = if (count == 0) "关闭" else "前后各 ${neighborPrefetchLabel(count)}",
                        onSelect = viewModel::setNeighborPrefetchCount,
                        enabled = detailEnabled,
                    )
                }
                settingsSection(selectedCategory, "auto-skip-vip-songs", 12.dp) {
                    val autoSkipVipSongs by viewModel.autoSkipVipSongs.collectAsStateWithLifecycle()
                    PlaybackSettingSwitch(
                        title = "没有 VIP 权限时自动跳过 VIP 歌曲",
                        checked = autoSkipVipSongs,
                        tag = "settings_auto_skip_vip_songs",
                        palette = palette,
                        onChange = viewModel::setAutoSkipVipSongs,
                    )
                }
                settingsSection(selectedCategory, "logged-in-sources", 12.dp) {
                    val onlyLoggedInSearchSources by viewModel.onlyLoggedInSearchSources.collectAsStateWithLifecycle()
                    PlaybackSettingSwitch(
                        title = "仅显示已登录搜索源",
                        description = "本地音乐始终显示",
                        checked = onlyLoggedInSearchSources,
                        tag = "settings_only_logged_in_search_sources",
                        palette = palette,
                        onChange = viewModel::setOnlyLoggedInSearchSources,
                    )
                }
            }
            if (selectedCategory == SettingsCategory.LISTENING) {
                SettingsSubgroupHeader("记录规则", first = true)
                settingsSection(selectedCategory, "listening-record", 12.dp) {
                    listeningRecordContent()
                }
                settingsSection(selectedCategory, "archive-short-previews", 12.dp) {
                    val archiveIncludeShortPreviews by viewModel.archiveIncludeShortPreviews.collectAsStateWithLifecycle()
                    PlaybackSettingSwitch(
                        title = "藏馆计入短试听",
                        description = "不足 45 秒",
                        checked = archiveIncludeShortPreviews,
                        tag = "settings_archive_include_short_previews",
                        palette = palette,
                        onChange = viewModel::setArchiveIncludeShortPreviews,
                    )
                }
                SettingsSubgroupHeader("统计音源")
                settingsSection(selectedCategory, "listening-calendar-sources", 0.dp) {
                    val sources by viewModel.listeningCalendarSources.collectAsStateWithLifecycle(initialValue = null)
                    ListeningCalendarSourceSection(sources, palette, viewModel::setListeningCalendarSourceIncluded)
                }
            }
            settingsSection(selectedCategory, "data-backup", 0.dp) {
                dataBackupContent()
            }
            settingsSection(selectedCategory, "version-update", 12.dp) {
                val updateState by updateViewModel.state.collectAsStateWithLifecycle()
                UpdateVersionCheckCard(
                    updateState = updateState,
                    glassShape = glassShape,
                    interactive = rootCardInteractive,
                    buttonContainerColor = updateButtonContainerColor,
                    buttonBorderColor = updateButtonBorderColor,
                    onRefreshCheck = { updateViewModel.check(manual = true, showDialog = false) },
                    onDownload = updateViewModel::download,
                    onCancelDownload = updateViewModel::cancelDownload,
                    onInstall = updateViewModel::install,
                    onPermissionNeeded = updateViewModel::installationPermissionNeeded,
                    onSettingsUnavailable = updateViewModel::installationSettingsUnavailable,
                    onOpenNotes = updateViewModel::openNotesDialog,
                )
            }
            settingsSection(selectedCategory, "backup-downloads", 0.dp) {
                // Keep the quieter card in the same artwork-derived color family as the primary card.
                backupDownloadsContent()
            }
            settingsSection(selectedCategory, "app-statement", 0.dp) {
                AppStatementSettingsContent(
                    glassShape = glassShape,
                    onResetOnboarding = viewModel::resetOnboardingGuides,
                )
            }
        }
        }
        }
        }
            })
            }
        }
        if (topLevelPage) {
            SettingsTopLevelFrame(expansion, pluginOwnsBack, pageActive, topLevelPageScroll, contentBottomPadding,
                collapsedBottomPadding, browseBottomPadding, navigateSettingsBack, onDismiss, windowOverlay, settingsContent)
        } else {
            LiquidGlassDialogFrame(
                title = category?.title ?: "设置", song = null, glassColor = playbackGlassColor,
                onDismiss = onDismiss,
                dismissEnabled = true,
                inputHandoff = inputHandoff,
                entryHandoff = entryHandoff,
                exitTransferTarget = exitTransferTarget,
                reopenInputAllowed = reopenInputAllowed,
                buttonGlassExpansion = true,
                overlayHost = settingsOverlayHost,
                inlineInHostWindow = true,
                overlayTag = "settings_same_window_overlay",
                motionSourceKey = SettingsCardSourceKey,
                dimBackdrop = false,
                onNavigateBack = navigateSettingsBack,
                childOwnsNextBack = { expansion.ownsBack },
                inPlaceBackGesture = if (pluginOwnsBack) null else GlassInPlaceBackGesture(
                    expansion::beginBackPreview, expansion::previewBack, expansion::cancelBackPreview,
                    onCommitted = expansion::commitBackPreview),
                headerContent = { close, enabled ->
                    SettingsNavigationHeader(category, { expansion.headingProgress }, close, enabled)
                },
                windowOverlay = windowOverlay,
            ) { settingsContent() }
        }
    }
}

@Composable
private fun SettingsTopLevelFrame(
    expansion: SettingsCategoryExpansionState,
    pluginOwnsBack: Boolean,
    pageActive: Boolean,
    pageScroll: ScrollState,
    contentBottomPadding: Dp,
    collapsedBottomPadding: Dp?,
    browseBottomPadding: (() -> Dp)?,
    onNavigateBack: () -> Unit,
    onDismiss: () -> Unit,
    windowOverlay: @Composable BoxScope.() -> Unit,
    content: @Composable () -> Unit,
) {
    BackHandler(enabled = pageActive && !expansion.ownsBack, onBack = onDismiss)
    BackHandler(enabled = pageActive && expansion.ownsBack && pluginOwnsBack, onBack = onNavigateBack)
    PredictiveBackHandler(enabled = pageActive && expansion.ownsBack && !pluginOwnsBack) { events ->
        expansion.beginBackPreview()
        try {
            events.collect { expansion.previewBack(it.progress) }
            expansion.commitBackPreview()
        } catch (_: CancellationException) {
            expansion.cancelBackPreview()
        }
    }
    CompositionLocalProvider(LocalRootCardSlotBridge provides null, LocalGlassPanelMotion provides null,
        LocalGlassDarkInk provides true, LocalPlaybackGlassOptics provides false) {
        GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
            val cardShape = rememberDemoGlassShape(26f, .8125f)
            val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val fallbackBottomSpace = collapsedBottomPadding?.let { navBarBottom + it } ?: contentBottomPadding
            Box(Modifier.fillMaxSize().testTag("settings_page")) {
                Column(
                    Modifier.fillMaxSize()
                        .verticalScroll(pageScroll)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp),
                ) {
                    SettingsNavigationHeader(expansion.category, { expansion.headingProgress },
                        onDismiss = {}, enabled = pageActive, showDismiss = false, pageHeader = true)
                    Box(Modifier.fillMaxWidth().testTag("settings_liquid_card")) {
                        val cardBackdropLayer = rememberGraphicsLayer()
                        val cardBackdrop = remember(cardBackdropLayer) {
                            CoverBackdrop(cardBackdropLayer, allowHalfFilterSampling = true)
                        }
                        var lastBackdropCategory by remember { mutableStateOf<SettingsCategory?>(null) }
                        SideEffect {
                            if (expansion.category != null) lastBackdropCategory = expansion.category
                        }
                        val backdropCategory = expansion.category
                            ?: lastBackdropCategory?.takeIf { expansion.progress > 0.001f }
                        val captureCardSurface = backdropCategory in setOf(
                            SettingsCategory.DEDICATED_SOURCE_DOWNLOAD,
                            SettingsCategory.UPDATES,
                            SettingsCategory.BACKUP,
                            SettingsCategory.APPEARANCE,
                            SettingsCategory.PLAYBACK,
                            SettingsCategory.LISTENING,
                            SettingsCategory.PLUGINS,
                        )
                        SettingsReferenceGlassBackground(
                            cardShape,
                            Modifier.matchParentSize()
                                .settingsCategoryGlassRebound(expansion)
                                .captureGlassBackdrop(
                                    backdrop = cardBackdrop,
                                    skipCapture = { !captureCardSurface },
                                ),
                            preferOpticalOutline = true,
                        )
                        CompositionLocalProvider(
                            LocalSettingsCardBackdrop provides cardBackdrop.takeIf { captureCardSurface },
                        ) {
                            Box(Modifier.fillMaxWidth().clip(cardShape)) { content() }
                        }
                    }
                    Spacer(
                        Modifier.fillMaxWidth().layout { measurable, constraints ->
                            val heightPx = (browseBottomPadding?.let { navBarBottom + it() } ?: fallbackBottomSpace)
                                .roundToPx()
                                .coerceAtLeast(0)
                            val placeable = measurable.measure(constraints.copy(minHeight = heightPx, maxHeight = heightPx))
                            layout(placeable.width, heightPx) { placeable.place(0, 0) }
                        },
                    )
                }
                windowOverlay()
            }
        }
    }
}

@Composable
private fun SettingsScrollAtTop(
    scroll: androidx.compose.foundation.ScrollState,
    enabled: Boolean,
    onChanged: (Boolean) -> Unit,
) {
    val currentOnChanged by rememberUpdatedState(onChanged)
    LaunchedEffect(scroll, enabled) {
        if (enabled) snapshotFlow { scroll.value == 0 }.collect { currentOnChanged(it) }
    }
}

/** First access is synchronous; later returns retain launchers until this settings owner is disposed. */
@Composable
private fun rememberSettingsCategoryVisited(selected: Boolean): Boolean {
    var visited by rememberSaveable { mutableStateOf(false) }
    SideEffect { if (selected && !visited) visited = true }
    return selected || visited
}

@Composable
private fun SettingsSubgroupHeader(title: String, first: Boolean = false) {
    Column(
        Modifier.fillMaxWidth()
            .padding(start = 18.dp, end = 18.dp, top = if (first) 6.dp else 14.dp, bottom = 4.dp),
    ) {
        if (!first) {
            Box(
                Modifier.fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .height(0.6.dp)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
            )
        }
        Text(
            text = title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.76f),
        )
    }
}

/** Group rows by breathing room within the shared surface. */
@Composable
private fun ColumnScope.settingsSection(category: SettingsCategory, key: String, gapAfter: Dp, content: @Composable () -> Unit) {
    if (key !in category.sectionKeys) return
    content()
    if (gapAfter > 0.dp) Spacer(Modifier.height(if (LocalSettingsDetailStyle.current) minOf(gapAfter, 6.dp) else gapAfter))
}

@Composable
private fun <T> PlaybackChoiceSetting(
    title: String, tag: String, value: T, options: List<T>, label: (T) -> String, optionId: (T) -> String,
    enabled: Boolean, onSelect: (T) -> Unit, stateLabel: String = label(value), description: String? = null,
    menuWidthDp: Dp = 120.dp,
) {
    var expanded by remember { mutableStateOf(false) }
    val sourceKey = remember(tag) { "$tag:${java.util.UUID.randomUUID()}" }
    val visual = rememberSurfaceVisual(recordOnDemand = true)
    val choice = label(value)
    val ink = MaterialTheme.colorScheme.onSurface
    val valueStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    val menuWidth = menuWidthDp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    SideEffect { visual.foreground = visual }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }

    Box(Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp))) {
        Row(
            Modifier.fillMaxWidth().armSurfaceVisualOnTouch(visual).testTag(tag)
                .semantics { stateDescription = stateLabel }
                .clickable(enabled = enabled, role = Role.Button) { expanded = true }
                .heightIn(min = 52.dp)
                .padding(start = 18.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                if (description != null) Text(description, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            Text(choice, Modifier.testTag("${tag}_value"),
                style = valueStyle, color = ink, maxLines = 1, softWrap = false)
            Box(Modifier.size(36.dp).surfaceControlSource(visual, listOf(sourceKey), 18.dp, embeddedIcon = true),
                contentAlignment = Alignment.Center) {
                SettingsChoiceChevrons(visual, ink.copy(alpha = .64f))
            }
        }
        LiquidGlassDropdownMenu(
            expanded = enabled && expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(menuWidth).testTag("${tag}_menu")
                .semantics { testTagsAsResourceId = true },
            returnTargetKey = sourceKey,
            ownerInline = true,
            songRowFluidMorph = true,
            paneTitle = title,
            alignToAnchorEnd = true,
            anchorToReturnTarget = true,
            anchorOpensDown = true,
            verticalContentPadding = SettingsChoiceMenuVerticalPadding,
        ) {
            val requestExit = LocalGlassMenuExit.current
            Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp).selectableGroup()) {
                for (option in options) {
                    val selected = value == option
                    Row(
                        Modifier.fillMaxWidth().height(SettingsChoiceHeight).clip(RoundedCornerShape(11.dp))
                            .testTag("${tag}_option_${optionId(option)}")
                            .selectable(selected = selected, role = Role.RadioButton, onClick = {
                                val select = {
                                    onSelect(option)
                                    expanded = false
                                }
                                if (requestExit == null) select() else requestExit(select)
                            })
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label(option), Modifier.weight(1f),
                            style = valueStyle, color = ink, maxLines = 1, softWrap = false)
                        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                            if (selected) Icon(Icons.Filled.Check, contentDescription = null, tint = ink)
                        }
                    }
                }
            }
        }
    }
}

private fun neighborPrefetchLabel(count: Int): String = if (count == 0) "关闭" else "$count 首"

@Composable
private fun ListeningCalendarSourceSection(
    settings: ListeningCalendarSourceSettings?,
    palette: ListeningCardPalette,
    onChange: (String, Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("聆听日历计入音源", Modifier.semantics { heading() },
            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text("仅统计已选音源",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (settings == null) return
    settings.names.forEach { (source, name) ->
        key(source) {
            PlaybackSettingSwitch(
                title = name,
                checked = source !in settings.excludedSources,
                tag = "settings_listening_calendar_source_${source.replace(':', '_')}",
                palette = palette,
                onChange = { included -> onChange(source, included) },
            )
        }
    }
}

@Composable
internal fun PlaybackSettingSwitch(
    title: String,
    description: String? = null,
    checked: Boolean,
    tag: String,
    palette: ListeningCardPalette,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(22.dp)
    val interaction = remember { MutableInteractionSource() }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val toggleWithFeedback: (Boolean) -> Unit = { next ->
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        onChange(next)
    }
    Row(
        Modifier.fillMaxWidth().settingsDetailSurface(shape)
            .testTag(tag).toggleable(value = checked, interactionSource = interaction,
                indication = null, enabled = enabled, role = Role.Switch, onValueChange = toggleWithFeedback)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (!description.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(description, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = null,
            interactionSource = interaction,
            settingsStyle = true,
            onDragToggle = toggleWithFeedback,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFFFFFCF7),
                checkedTrackColor = palette.accent,
                checkedBorderColor = palette.todayOutline,
                uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .74f),
                uncheckedTrackColor = palette.comparisonTrack,
                uncheckedBorderColor = palette.accentMuted.copy(alpha = .72f),
            ),
        )
    }
}
