package com.songguomusic.app.ui.screens.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.components.MusicListRowMetrics
import com.songguomusic.app.ui.theme.SongText as Text

private val SearchHistoryControlShape = RoundedCornerShape(22.dp)

/** Share the result row's painted endpoints with its floating type navigation. */
internal object SearchResultRowMetrics {
    val ContentStart = 16.dp
    val ContentEnd = 8.dp
    val ArtworkSize = MusicListRowMetrics.ArtworkSize
    val ArtworkGap = 12.dp
    val TextStart = ContentStart + ArtworkSize + ArtworkGap
    val NextActionSize = 34.dp
    val NextIconSize = 21.dp
    // ic_play_next_add.xml has a 24-unit viewport and its rightmost path ends at x=20.
    // Include that transparent inset; neither the touch target nor Icon box is the ink edge.
    val PaintedEnd = ContentEnd + (NextActionSize - NextIconSize) / 2f + NextIconSize * (4f / 24f)
}

/** The same floating glass, selected lens and direct manipulation as the music dock. */
@Composable
internal fun SearchResultKindSelector(
    selected: SearchResultKind,
    onSelect: (SearchResultKind) -> Unit,
    source: MusicSource,
    inputAllowed: () -> Boolean,
    kinds: List<SearchResultKind>,
) {
    SearchFloatingTypeNavigation(selected, onSelect, source,
        modifier = Modifier.padding(top = 8.dp, bottom = 12.dp), inputAllowed = inputAllowed, kinds = kinds)
}

@Composable
internal fun SearchHistoryPanel(
    history: List<String>,
    onClear: () -> Unit,
    onQueryClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val canClear = history.isNotEmpty()
    val clear: @Composable () -> Unit = {
        Row(Modifier.height(44.dp).clip(SearchHistoryControlShape)
            .background(ink.copy(alpha = if (canClear) .07f else .035f))
            .clickable(enabled = canClear, role = Role.Button, onClickLabel = "清空搜索记录", onClick = onClear)
            .testTag("search_history_clear")
            .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val tint = ink.copy(alpha = if (canClear) .76f else .32f)
            Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(17.dp), tint = tint)
            Text("清空", style = MaterialTheme.typography.labelMedium, color = tint,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Column(modifier.verticalScroll(rememberScrollState())
        .padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (history.isEmpty()) {
            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.History, null, Modifier.size(19.dp), tint = secondary.copy(alpha = .70f))
                Text("暂无记录", modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = secondary)
                clear()
            }
        } else {
            SearchHistoryRows(history.size, clear = clear) {
                history.forEach { query ->
                    Row(Modifier.heightIn(min = 44.dp).clip(SearchHistoryControlShape)
                        .background(ink.copy(alpha = .065f))
                        .clickable(role = Role.Button, onClick = { onQueryClick(query) })
                        .testTag("search_history_item")
                        .semantics(mergeDescendants = true) { contentDescription = query }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null, Modifier.size(16.dp), tint = secondary)
                        Text(query, modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge, color = ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Equal-width record columns; the last row's trailing edge belongs to Clear. */
@Composable
private fun SearchHistoryRows(
    recordCount: Int,
    clear: @Composable () -> Unit,
    records: @Composable () -> Unit,
) {
    Layout(modifier = Modifier.fillMaxWidth(), content = {
        records()
        clear()
    }) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = 8.dp.roundToPx()
        // Normal phones use two columns; narrow windows / large fonts keep readable cells.
        val minCellWidth = (136.dp.toPx() * fontScale.coerceAtLeast(1f)).toInt().coerceAtLeast(1)
        val columns = ((width + gap) / (minCellWidth + gap)).coerceIn(1, 3)
        val cellWidth = ((width - gap * (columns - 1)) / columns).coerceAtLeast(0)
        val chipConstraints = Constraints(minWidth = cellWidth, maxWidth = cellWidth,
            maxHeight = constraints.maxHeight)
        // Each child is measured once. Text elides visually, while callbacks keep the full query.
        val chips = measurables.take(recordCount).map { it.measure(chipConstraints) }
        val clearButton = measurables.last().measure(
            Constraints(maxWidth = cellWidth, maxHeight = constraints.maxHeight))
        val rowHeight = maxOf(chips.maxOfOrNull { it.height } ?: 0, clearButton.height)
        // Partial rows can share their trailing cell with Clear; full rows get a new final row.
        val clearRow = recordCount / columns
        layout(width, (clearRow + 1) * rowHeight + clearRow * gap) {
            chips.forEachIndexed { index, chip ->
                val column = index % columns
                // Distribute pixel rounding into the gaps, keeping every chip exactly as wide.
                val x = if (columns == 1) 0 else column * (width - cellWidth) / (columns - 1)
                val y = (index / columns) * (rowHeight + gap) + (rowHeight - chip.height) / 2
                chip.placeRelative(x, y)
            }
            clearButton.placeRelative((width - clearButton.width).coerceAtLeast(0),
                clearRow * (rowHeight + gap) + (rowHeight - clearButton.height) / 2)
        }
    }
}
