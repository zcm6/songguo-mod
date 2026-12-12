package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField

import com.songguomusic.app.ui.theme.SongText as Text

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import com.songguomusic.app.ui.motion.LocalSongMotion
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.R
import java.util.UUID

@Composable
internal fun ColumnScope.CloudPlaylistCreationEditor(
    song: Song,
    name: String,
    onNameChange: (String) -> Unit,
    onBack: () -> Unit,
    onComplete: () -> Unit,
    onBusyChange: (Boolean) -> Unit,
    expectedOwner: String,
    viewModel: CloudPlaylistCreationViewModel = hiltViewModel(),
) {
    val id = key(song.platformRowKey(), expectedOwner) { rememberSaveable { UUID.randomUUID().toString() } }
    var submitted by key(id) { rememberSaveable { mutableStateOf(false) } }
    val operation = remember(viewModel, id) { viewModel.operation(id, song, expectedOwner, restoredSubmission = submitted) }
    val state by operation.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    DisposableEffect(viewModel, id) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.forget(id) }
    }
    SideEffect { onBusyChange(state.busy) }
    val complete = glassCommittedAction { onComplete() }
    LaunchedEffect(state.complete) { if (state.complete) complete() }
    PlaylistCreationForm(
        name = if (state.created) state.name else name,
        onNameChange = onNameChange,
        onBack = { if (!state.busy) onBack() }, backDismisses = false,
        onSubmit = { submitted = true; viewModel.submit(id, name) },
        busy = state.busy, nameEnabled = !state.created && !state.uncertainCreation,
        error = state.error,
        canSubmit = operation.validationError == null && !state.uncertainCreation && !state.accountChanged,
        submitLabel = when {
            state.busy && state.created -> "正在收藏…"
            state.busy -> "正在创建…"
            state.created -> "重试收藏"
            else -> "创建并收藏"
        },
    )
}

/** Shared form keeps local and cloud creation visually identical, including IME/validation. */
@Composable
internal fun ColumnScope.PlaylistCreationForm(
    name: String,
    onNameChange: (String) -> Unit,
    onBack: () -> Unit,
    onSubmit: () -> Unit,
    busy: Boolean = false,
    nameEnabled: Boolean = true,
    canSubmit: Boolean = true,
    error: String? = null,
    submitLabel: String? = null,
    backDismisses: Boolean = true,
) {
    val enabled = !busy && canSubmit && name.isNotBlank()
    val shape = RoundedCornerShape(18.dp)
    val ink = MaterialTheme.colorScheme.onSurface
    val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
        .animateContentSize(LocalSongMotion.current.surface()).padding(18.dp)) {
        OutlinedTextField(
            value = name, onValueChange = onNameChange, enabled = !busy && nameEnabled,
            modifier = Modifier.fillMaxWidth().testTag("collect_playlist_name"),
            singleLine = true, label = { Text("歌单名称") }, placeholder = { Text(stringResource(R.string.playlist_name_hint)) },
            shape = shape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (enabled) onSubmit() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = ink, unfocusedTextColor = ink,
                disabledTextColor = secondaryInk, cursorColor = ink,
                focusedContainerColor = Color.White.copy(alpha = .07f), unfocusedContainerColor = Color.White.copy(alpha = .04f),
                disabledContainerColor = Color.White.copy(alpha = .025f),
                focusedBorderColor = Color.White.copy(alpha = .65f), unfocusedBorderColor = Color.White.copy(alpha = .25f),
                focusedLabelColor = ink, unfocusedLabelColor = secondaryInk,
            ),
        )
        error?.let {
            Text(it, Modifier.padding(top = 12.dp).testTag("collect_playlist_error"),
                style = MaterialTheme.typography.bodySmall, color = secondaryInk)
        }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlaylistFormAction("返回", !busy, if (backDismisses) glassDismissAction(onBack) else onBack, Modifier.weight(1f))
            PlaylistFormAction(submitLabel ?: stringResource(R.string.create_and_add), enabled, onSubmit, Modifier.weight(1f).testTag("collect_playlist_submit"))
        }
    }
}

@Composable
private fun PlaylistFormAction(label: String, enabled: Boolean, action: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Box(modifier.nestedGlassFill(shape, strength = .07f).liquidTouchLight(shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = action).padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        Text(label, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .45f), style = MaterialTheme.typography.labelLarge)
    }
}
