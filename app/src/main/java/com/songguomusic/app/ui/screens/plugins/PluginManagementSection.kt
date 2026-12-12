package com.songguomusic.app.ui.screens.plugins

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.GlassDropdownMenuItem
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassSwitch
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SongRowMoreGlyph
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private data class PluginTextPrompt(
    val title: String,
    val label: String,
    val initial: String = "",
    val multiline: Boolean = false,
    val secret: Boolean = false,
    val allowBlank: Boolean = false,
    val confirm: (String) -> Unit,
)

private data class PluginConfirmation(val title: String, val text: String, val confirm: () -> Unit)

/** One lazy viewport inside the existing settings glass carrier. */
@Composable
internal fun PluginManagementSection(
    viewModel: PluginManagementViewModel,
    modifier: Modifier = Modifier,
    showDialogs: Boolean = true,
    sourceOnly: Boolean = false,
    nestedInScrollContainer: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val plugin = plugins.firstOrNull { it.manifest.id == state.pluginId }
    val page = state.page
    var playbackOwner by remember { mutableStateOf<Any?>(null) }
    LifecycleResumeEffect(viewModel, showDialogs) {
        playbackOwner = if (showDialogs) Any() else null
        onPauseOrDispose { playbackOwner = null }
    }
    val rows = remember(page) { page?.let { pluginCatalogRows(it.payload, it.method) }.orEmpty() }
    val listState = rememberLazyListState()
    val busy = state.operation != null
    val visibleOperation = state.operation.takeUnless { state.togglingPlugin }
    val showSwitchBusy = visibleOperation != null
    var prompt by remember { mutableStateOf<PluginTextPrompt?>(null) }
    var confirmation by remember { mutableStateOf<PluginConfirmation?>(null) }
    val importZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::install)
    }
    LaunchedEffect(Unit) { viewModel.initialize() }
    LaunchedEffect(showDialogs, state.loginInProgress) {
        if (!showDialogs && state.loginInProgress) viewModel.leaveSection()
    }
    DisposableEffect(viewModel) { onDispose { viewModel.leaveSection() } }
    LaunchedEffect(state.pluginId, state.pages.size, page?.method, page?.arguments) { listState.scrollToItem(0) }

    Column(modifier.testTag("settings_plugin_management")) {
        if (sourceOnly && plugin?.enabled == true) PluginAccount(state, viewModel, !busy)
        if (state.loading || visibleOperation != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 18.dp).testTag("plugin_management_progress"))
        }
        val sections = buildList<Pair<Any, @Composable () -> Unit>> {
            fun add(key: Any, content: @Composable () -> Unit) { add(key to content) }
            if (state.error != null || state.notice != null || visibleOperation != null) {
                add("status") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                        Text(state.error ?: visibleOperation ?: state.notice.orEmpty(),
                            color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall)
                        if (state.error != null || state.notice != null) TextButton(onClick = viewModel::dismissMessage) { Text("收起") }
                    }
                }
            }
            if (plugin == null) {
                add("import") {
                    Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PluginAction("导入 ZIP", {
                            if (!busy) importZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                        }, Modifier.weight(1f), !showSwitchBusy)
                        PluginAction("从 GitHub 安装", {
                            if (!busy) prompt = PluginTextPrompt("从 GitHub 安装", "仓库地址或 owner/repo", confirm = viewModel::installRepository)
                        }, Modifier.weight(1f), !showSwitchBusy)
                    }
                }
                plugins.forEach { installed ->
                    add("plugin:${installed.manifest.id}") {
                        PluginManagerRow(installed, showSwitchBusy, { if (!busy) viewModel.select(installed.manifest.id) },
                            { enabled -> if (!busy) viewModel.setEnabled(installed.manifest.id, enabled) })
                        PluginDivider()
                    }
                }
                if (plugins.isEmpty() && !busy) add("empty") {
                    PluginEmpty("还没有插件", "导入 MyGo 插件 ZIP，或填写插件的 GitHub 仓库地址。")
                }
            } else if (page == null) {
                if (!sourceOnly) add("source") {
                    PluginManagerRow(plugin, showSwitchBusy, null, { enabled -> if (!busy) viewModel.setEnabled(plugin.manifest.id, enabled) })
                }
                if (plugin.enabled) {
                    if (!sourceOnly) add("account") { PluginAccount(state, viewModel, !busy) }
                    if ("stream" in state.capabilities) add("quality") {
                        val quality = remember(plugin.manifest.id, state.settingsRevision) {
                            viewModel.repository.store.setting(plugin.manifest.id, "songPlaybackQuality").ifBlank { "high" }
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                            Text("播放音质", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth()) {
                                listOf("standard" to "标准", "high" to "高音质", "lossless" to "无损").forEach { (value, label) ->
                                    TextButton(enabled = !busy, modifier = Modifier.weight(1f), onClick = {
                                        viewModel.saveSetting(plugin.manifest.id, "songPlaybackQuality", value)
                                    }) {
                                        Text(label, fontWeight = if (quality == value) FontWeight.Bold else FontWeight.Normal,
                                            color = if (quality == value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                    add("search") {
                        if ("search" in state.capabilities) PluginSearch { query, kind ->
                            viewModel.open("搜索 · $query", "search", buildJsonObject { put("query", query); put("kind", kind); put("offset", 0) })
                        }
                    }
                    val navigation = pluginNavigation(plugin, state.capabilities)
                    navigation.forEach { (label, method, target) ->
                        add("navigation:$method:$target") {
                            PluginNavigationRow(label, onClick = {
                                viewModel.open(label, method, if (target.isNotBlank()) buildJsonObject { put("page", target) } else JsonObject(emptyMap()))
                            })
                        }
                    }
                    if ("createPlaylist" in state.capabilities) add("new-playlist") {
                        PluginNavigationRow("新建歌单", onClick = {
                            prompt = PluginTextPrompt("新建歌单", "歌单名称", confirm = { name ->
                                viewModel.write("createPlaylist", buildJsonObject { put("name", name) }, "歌单已创建")
                            })
                        })
                    }
                } else add("enable-hint") {
                    Text("启用后可打开此音源的功能。", Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (plugin.error != null) add("plugin-error") {
                    Text(plugin.error.orEmpty(), Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (plugin.manifest.id == "mygotify") add("actual-source") {
                    Text("Spotify 目录 · YouTube Music 音频", Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!sourceOnly) {
                    if (plugin.manifest.settings.isNotEmpty()) add("settings-title") { PluginHeading("插件设置") }
                    plugin.manifest.settings.forEach { setting ->
                        add("setting:${setting.key}") {
                            val value = remember(plugin.manifest.id, setting.key, state.settingsRevision) {
                                viewModel.repository.store.setting(plugin.manifest.id, setting.key)
                            }
                            val secret = isSecretSetting(setting.key)
                            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(setting.label, style = MaterialTheme.typography.bodyLarge)
                                        Text(if (value.isBlank()) "未填写" else if (secret) "已填写" else value,
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    TextButton(enabled = !busy, onClick = {
                                        prompt = PluginTextPrompt("插件设置", setting.label, value, secret = secret, allowBlank = true,
                                            confirm = { viewModel.saveSetting(plugin.manifest.id, setting.key, it) })
                                    }) { Text("编辑") }
                                }
                                if (setting.help.isNotBlank()) Text(setting.help, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (setting.link.isNotBlank()) PluginExternalLink(setting.link)
                            }
                        }
                    }
                    add("permissions") {
                        PluginHeading("插件权限")
                        Text(plugin.manifest.permissions.network.joinToString("\n").ifBlank { "未声明网络域名" },
                            Modifier.padding(horizontal = 18.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (plugin.manifest.permissions.process.isNotEmpty()) Text("辅助程序 · ${plugin.manifest.permissions.process.joinToString("、")}",
                            Modifier.padding(horizontal = 18.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    add("remove") {
                        TextButton(enabled = !busy, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp), onClick = {
                            confirmation = PluginConfirmation("移除插件", "移除 ${plugin.manifest.name}？") {
                                viewModel.remove(plugin.manifest.id)
                            }
                        }) { Text("移除插件", color = MaterialTheme.colorScheme.error) }
                    }
                }
            } else {
                add("page-header") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(page.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = viewModel::refresh, enabled = !state.loading && !busy) { Text(if (page.method == "stationNext") "换一批" else "刷新") }
                        }
                        val payload = page.payload as? JsonObject
                        val subtitle = payload?.pluginText("subtitle").orEmpty()
                        val description = payload?.pluginText("description").orEmpty()
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (plugin.manifest.id == "mygotify") Text("音频来源 · YouTube Music", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                add("page-actions") {
                    PluginPageActions(page, state, viewModel,
                        requestText = { prompt = it }, requestConfirmation = { confirmation = it })
                }
                rows.forEachIndexed { index, row ->
                    add("catalog:$index:${row.kind}:${row.value.pluginText("id")}") {
                        when (row.kind) {
                            "heading" -> PluginHeading(row.title, row.subtitle)
                            "empty" -> Text(row.title, Modifier.padding(18.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            "track" -> {
                                val trackIndex = rows.take(index).count { it.kind == "track" }
                                PluginTrackRow(row, state, !busy,
                                    onPlay = {
                                        val owner = playbackOwner
                                        if (owner != null) viewModel.play(page, rows, trackIndex) { playbackOwner === owner }
                                    },
                                    viewModel = viewModel, trackIndex = trackIndex)
                            }
                            "comment" -> PluginCommentRow(row, state, viewModel)
                            else -> PluginNavigationRow(row.title, row.subtitle, row.image,
                                onClick = { openCatalogRow(row, viewModel) })
                        }
                    }
                }
                val more = (page.payload as? JsonObject)?.pluginFlag("more") == true
                if (more) add("more") {
                    PluginAction("下一页", viewModel::nextPage, Modifier.fillMaxWidth().padding(18.dp), !state.loading && !busy)
                }
                if (rows.isEmpty() && !state.loading && page.payload != JsonNull) add("no-content") {
                    PluginEmpty("暂无内容", "此音源当前没有返回可显示的内容。")
                }
            }
            add("bottom-space") { Spacer(Modifier.height(16.dp)) }
        }
        if (nestedInScrollContainer) {
            Column(Modifier.fillMaxWidth()) {
                sections.forEach { (itemKey, itemContent) ->
                    androidx.compose.runtime.key(itemKey) { itemContent() }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = listState,
                verticalArrangement = Arrangement.spacedBy(0.dp)) {
                sections.forEach { (itemKey, itemContent) ->
                    item(key = itemKey) { itemContent() }
                }
            }
        }
    }
    if (showDialogs) {
        prompt?.let { request ->
            PluginInputDialog(request, onDismiss = { prompt = null }) { value ->
                prompt = null
                request.confirm(value)
            }
        }
        confirmation?.let { request ->
            LiquidGlassDialogFrame(request.title, null, MaterialTheme.colorScheme.primary, { confirmation = null }) {
                Text(request.text, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PluginAction("取消", { confirmation = null }, Modifier.weight(1f))
                    PluginAction("确认", { confirmation = null; request.confirm() }, Modifier.weight(1f))
                }
            }
        }
        state.playlistChoices?.let { choices ->
            LiquidGlassDialogFrame("添加到歌单", null, MaterialTheme.colorScheme.primary, viewModel::dismissPlaylistPicker) {
                Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (choices.isEmpty()) Text("此账号还没有可添加歌曲的自建歌单。", Modifier.padding(18.dp))
                    choices.forEach { playlist -> PluginNavigationRow(playlist.pluginText("name"),
                        onClick = { viewModel.addToPlaylist(playlist) }) }
                }
            }
        }
        if (state.loginInProgress) state.pluginId?.let { PluginLoginHost(viewModel.repository, it) }
    }
}

@Composable
private fun PluginManagerRow(plugin: InstalledMusicPlugin, busy: Boolean, onOpen: (() -> Unit)?, onEnabled: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier)
        .padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        SoftLiquidIcon(SoftLiquidGlyph.LIBRARY, modifier = Modifier.size(30.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(plugin.manifest.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text("${plugin.manifest.version} · ${if (plugin.enabled) "已启用" else "已停用"}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (plugin.error != null) Text(plugin.error.orEmpty(), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        GlassSwitch(checked = plugin.enabled, onCheckedChange = onEnabled, enabled = !busy, settingsStyle = true, steadyThumb = true,
            modifier = Modifier.testTag("plugin_enable_${plugin.manifest.id}"))
    }
}

@Composable
private fun PluginAccount(state: PluginManagementState, viewModel: PluginManagementViewModel, enabled: Boolean) {
    if ("account" !in state.capabilities && "signIn" !in state.capabilities) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(state.account?.pluginText("name")?.ifBlank { "已登录" } ?: "尚未登录此音源",
                style = MaterialTheme.typography.bodyMedium)
            state.account?.pluginText("page")?.takeIf(String::isNotBlank)?.let { page ->
                TextButton(enabled = enabled, onClick = { viewModel.open("我的主页", "browse", buildJsonObject { put("page", page) }) }) { Text("我的主页") }
            }
        }
        if (state.account != null && "signOut" in state.capabilities) {
            TextButton(enabled = enabled, onClick = viewModel::signOut) { Text("退出登录") }
        } else if ("signIn" in state.capabilities) {
            TextButton(enabled = enabled, onClick = viewModel::signIn) { Text("登录") }
        }
    }
}

@Composable
private fun PluginSearch(onSearch: (String, String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("tracks") }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp)) {
        PluginTextField(query, { query = it }, "搜索此音源", keyboardActions = KeyboardActions(onSearch = {
            if (query.isNotBlank()) onSearch(query.trim(), kind)
        }), imeAction = ImeAction.Search)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("tracks" to "歌曲", "albums" to "专辑", "artists" to "歌手", "playlists" to "歌单", "shows" to "播客").forEach { (value, label) ->
                TextButton(onClick = { kind = value }) {
                    Text(label, fontWeight = if (kind == value) FontWeight.Bold else FontWeight.Normal,
                        color = if (kind == value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        PluginAction("搜索", { onSearch(query.trim(), kind) }, Modifier.fillMaxWidth(), query.isNotBlank())
    }
}

@Composable
private fun PluginTrackRow(
    row: PluginCatalogRow,
    state: PluginManagementState,
    enabled: Boolean,
    onPlay: () -> Unit,
    viewModel: PluginManagementViewModel,
    trackIndex: Int,
) {
    var expanded by remember { mutableStateOf(false) }
    val track = row.value
    val id = track.pluginText("id")
    val likeMethod = if (track.pluginText("showId").isNotBlank()) "likeEpisode" else "like"
    val liked = state.liked[id] ?: (state.page?.method == "liked")
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(enabled = enabled && !track.pluginFlag("unavailable"), role = Role.Button, onClick = onPlay)
        .padding(start = 18.dp, end = 8.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        PluginArtwork(row.image, id)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (track.pluginFlag("unavailable")) "当前账号无法播放" else row.subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            val menuKey = "plugin-track-actions:${LocalSurfaceOwner.current}:${state.pluginId}:$id:$trackIndex"
            val source = rememberSurfaceVisual()
            val glyph = rememberSurfaceVisual()
            SideEffect { source.foreground = glyph }
            GlassIconButton(onClick = { expanded = true }, enabled = enabled, trackSource = false,
                modifier = Modifier.size(48.dp).surfaceControlSource(source, listOf(menuKey), cornerRadius = 24.dp, embeddedIcon = true)) {
                Box(Modifier.fillMaxSize().recordSurfaceVisual(glyph), contentAlignment = Alignment.Center) {
                    SongRowMoreGlyph(source, "歌曲操作", Modifier.size(20.dp))
                }
            }
            LiquidGlassDropdownMenu(expanded, { expanded = false }, ownerInline = true, returnTargetKey = menuKey,
                anchorOpensDown = true, sourceShadowElevationDp = 0f, songRowFluidMorph = true) {
                if (likeMethod in state.capabilities) GlassDropdownMenuItem(text = { Text(if (liked) "取消喜欢" else "喜欢") },
                    onClick = { expanded = false; viewModel.toggleLike(track) })
                if ("addToPlaylist" in state.capabilities && "playlists" in state.capabilities) GlassDropdownMenuItem(text = { Text("添加到歌单") },
                    onClick = { expanded = false; viewModel.choosePlaylist(track) })
                val playlist = (state.page?.payload as? JsonObject)?.takeIf { state.page?.method == "playlist" && it.pluginFlag("mine") && !it.pluginFlag("fixed") }
                if (playlist != null && "removeFromPlaylist" in state.capabilities) GlassDropdownMenuItem(text = { Text("从歌单移除") }, onClick = {
                    expanded = false
                    viewModel.write("removeFromPlaylist", buildJsonObject { put("id", playlist.pluginText("id")); put("trackIds", JsonArray(listOf(JsonPrimitive(id)))) }, "已从歌单移除")
                })
                if (playlist != null && "movePlaylistTrack" in state.capabilities) {
                    val trackCount = playlist.pluginObjects("tracks").size
                    if (trackIndex > 0) GlassDropdownMenuItem(text = { Text("在歌单中上移") }, onClick = {
                        expanded = false
                        viewModel.write("movePlaylistTrack", buildJsonObject {
                            put("id", playlist.pluginText("id")); put("from", trackIndex); put("to", trackIndex - 1)
                        }, "歌曲顺序已更新")
                    })
                    if (trackIndex < trackCount - 1) GlassDropdownMenuItem(text = { Text("在歌单中下移") }, onClick = {
                        expanded = false
                        viewModel.write("movePlaylistTrack", buildJsonObject {
                            put("id", playlist.pluginText("id")); put("from", trackIndex); put("to", trackIndex + 1)
                        }, "歌曲顺序已更新")
                    })
                }
                if ("comments" in state.capabilities) GlassDropdownMenuItem(text = { Text("评论") }, onClick = {
                    expanded = false
                    viewModel.open("${row.title} · 评论", "comments", buildJsonObject { put("trackId", id); put("offset", 0) })
                })
                val album = track["album"] as? JsonObject
                if (album != null && album.pluginText("id").isNotBlank() && "album" in state.capabilities) GlassDropdownMenuItem(text = { Text("查看专辑") }, onClick = {
                    expanded = false
                    viewModel.open(album.pluginText("name"), "album", buildJsonObject { put("id", album.pluginText("id")) })
                })
                track.pluginObjects("artists").filter { it.pluginText("id").isNotBlank() }.forEach { artist ->
                    if ("artist" in state.capabilities) GlassDropdownMenuItem(text = { Text("歌手 · ${artist.pluginText("name")}") }, onClick = {
                        expanded = false
                        viewModel.open(artist.pluginText("name"), "artist", buildJsonObject { put("id", artist.pluginText("id")) })
                    })
                }
            }
        }
    }
}

@Composable
private fun PluginPageActions(
    page: PluginPage,
    state: PluginManagementState,
    viewModel: PluginManagementViewModel,
    requestText: (PluginTextPrompt) -> Unit,
    requestConfirmation: (PluginConfirmation) -> Unit,
) {
    val payload = page.payload as? JsonObject ?: return
    val enabled = state.operation == null
    val entity = when (page.method) { "album", "artist", "show" -> payload[page.method] as? JsonObject; "playlist" -> payload; else -> null }
    val saveMethod = when (page.method) { "album" -> "saveAlbum"; "artist" -> "followArtist"; "show" -> "subscribeShow"; "playlist" -> "savePlaylist"; else -> "" }
    val savedFlag = when (page.method) { "artist" -> "following"; "show" -> "subscribed"; else -> "saved" }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (entity != null && saveMethod in state.capabilities && !(page.method == "playlist" && entity.pluginFlag("mine"))) {
            val saved = entity.pluginFlag(savedFlag)
            PluginAction(if (saved) "取消收藏" else "收藏", {
                viewModel.write(saveMethod, buildJsonObject { put("id", entity.pluginText("id")); put("on", !saved) }, if (saved) "已取消收藏" else "已收藏")
            }, Modifier.fillMaxWidth(), enabled)
        }
        if (page.method == "playlist" && payload.pluginFlag("mine") && !payload.pluginFlag("fixed")) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if ("renamePlaylist" in state.capabilities) PluginAction("重命名", {
                    requestText(PluginTextPrompt("重命名歌单", "歌单名称", payload.pluginText("name"), confirm = { name ->
                        viewModel.write("renamePlaylist", buildJsonObject { put("id", payload.pluginText("id")); put("name", name) }, "歌单已重命名")
                    }))
                }, Modifier.weight(1f), enabled)
                if ("deletePlaylist" in state.capabilities) PluginAction("删除歌单", {
                    requestConfirmation(PluginConfirmation("删除歌单", "删除账号中的“${payload.pluginText("name")}”？") {
                        viewModel.write("deletePlaylist", buildJsonObject { put("id", payload.pluginText("id")) }, "歌单已删除", viewModel::back)
                    })
                }, Modifier.weight(1f), enabled)
            }
        }
        if (page.method == "comments" && "postComment" in state.capabilities) PluginAction("发表评论", {
            requestText(PluginTextPrompt("发表评论", "评论内容", multiline = true, confirm = { text ->
                viewModel.write("postComment", buildJsonObject { put("trackId", page.arguments.pluginText("trackId")); put("text", text) }, "评论已发送")
            }))
        }, Modifier.fillMaxWidth(), enabled)
    }
}

@Composable
private fun PluginCommentRow(row: PluginCatalogRow, state: PluginManagementState, viewModel: PluginManagementViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(row.title, style = MaterialTheme.typography.labelLarge)
        Text(row.subtitle, style = MaterialTheme.typography.bodyMedium)
        if ("likeComment" in state.capabilities) TextButton(enabled = state.operation == null, onClick = {
            viewModel.write("likeComment", buildJsonObject {
                put("trackId", state.page?.arguments?.pluginText("trackId").orEmpty())
                put("commentId", row.value.pluginText("id")); put("on", !row.value.pluginFlag("liked"))
            }, "评论点赞已更新")
        }) { Text(if (row.value.pluginFlag("liked")) "取消点赞" else "点赞") }
    }
    PluginDivider()
}

@Composable
private fun PluginNavigationRow(title: String, subtitle: String = "", image: String = "", onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (image.isNotBlank()) { PluginArtwork(image, title); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PluginArtwork(url: String, seed: String) {
    val normalized = url.replace("{size}", "160").replace("%7Bsize%7D", "160", ignoreCase = true)
    ArtworkImage(normalized.takeIf(String::isNotBlank)?.let(Uri::parse), Modifier.size(48.dp), cornerRadius = 8.dp, fallbackSeed = seed)
}

@Composable
private fun PluginHeading(title: String, subtitle: String = "") {
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 20.dp, bottom = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PluginDivider() {
    if (!com.songguomusic.app.ui.components.LocalSettingsDetailStyle.current) {
        HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .09f))
    }
}

@Composable
private fun PluginEmpty(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PluginAction(label: String, action: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    UpdateActionButton(label, action, modifier, containerColor = MaterialTheme.colorScheme.primary.copy(alpha = .10f),
        borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f), contentColor = MaterialTheme.colorScheme.onSurface, enabled = enabled)
}

@Composable
private fun PluginInputDialog(request: PluginTextPrompt, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember(request) { mutableStateOf(request.initial) }
    LiquidGlassDialogFrame(request.title, null, MaterialTheme.colorScheme.primary, onDismiss) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PluginTextField(value, { value = it }, request.label, singleLine = !request.multiline, secret = request.secret)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PluginAction("取消", onDismiss, Modifier.weight(1f))
                PluginAction("保存", { onConfirm(if (request.secret) value else value.trim()) }, Modifier.weight(1f), request.allowBlank || value.isNotBlank())
            }
        }
    }
}

@Composable
private fun PluginTextField(
    value: String, onValueChange: (String) -> Unit, label: String,
    singleLine: Boolean = true, secret: Boolean = false,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    imeAction: ImeAction = ImeAction.Done,
) {
    OutlinedTextField(value, onValueChange, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = singleLine, minLines = if (singleLine) 1 else 3, maxLines = if (singleLine) 1 else 6,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(imeAction = imeAction), keyboardActions = keyboardActions,
        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent))
}

@Composable
private fun PluginExternalLink(url: String) {
    val uriHandler = LocalUriHandler.current
    if (url.startsWith("https://") || url.startsWith("http://")) TextButton(onClick = { uriHandler.openUri(url) }) { Text("打开说明页面") }
}

private fun isSecretSetting(key: String): Boolean = key.lowercase().let { value ->
    listOf("password", "cookie", "token", "secret", "spdc", "sp_dc").any(value::contains)
}

private fun pluginNavigation(plugin: InstalledMusicPlugin, capabilities: Set<String>): List<Triple<String, String, String>> {
    val labels = mapOf("home" to "发现", "liked" to "喜欢的音乐", "savedAlbums" to "收藏专辑", "stations" to "电台", "shows" to "播客", "playlists" to "我的歌单", "recent" to "最近播放")
    val result = plugin.manifest.navigation.mapNotNull { item ->
        if (!item.page.isNullOrBlank() && "browse" in capabilities) Triple(item.title ?: "浏览", "browse", item.page.orEmpty())
        else item.builtin?.takeIf { it in capabilities }?.let { method -> Triple(item.title ?: labels[method] ?: method, method, "") }
    }.toMutableList()
    val automatic = if (result.isEmpty()) labels.keys else listOf("playlists", "recent")
    automatic.filter { method -> method in capabilities && result.none { it.second == method && it.third.isBlank() } }.forEach { method ->
        result.add(Triple(labels[method] ?: method, method, ""))
    }
    return result.distinctBy { it.second to it.third }
}

private fun openCatalogRow(row: PluginCatalogRow, viewModel: PluginManagementViewModel) {
    when (row.kind) {
        "link" -> viewModel.open(row.title, "browse", buildJsonObject { put("page", row.value.pluginText("page")) })
        "station" -> viewModel.open(row.title, "stationNext", buildJsonObject { put("id", row.value.pluginText("id")) })
        else -> viewModel.open(row.title, row.kind, buildJsonObject { put("id", row.value.pluginText("id")); if (row.kind == "show") put("offset", 0) })
    }
}
