package org.opents.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun PokeButton(inbox: PokeInbox) {
    val count = inbox.entries.size
    if (count == 0) return
    val label = stringResource(R.string.pending_pokes, count)
    IconButton(onClick = { inbox.open() }, modifier = Modifier.semantics { contentDescription = label }) {
        BadgedBox(badge = {
            Badge { Text(if (count > 99) "99+" else count.toString(), Modifier.clearAndSetSemantics {}) }
        }) {
            HomeIcon(R.drawable.ic_poke)
        }
    }
}

@Composable
internal fun PokeBanner(hub: ConnectionHub) {
    val inbox = hub.pokes
    val poke = inbox.banner ?: return
    val accessibility = LocalAccessibilityManager.current
    val progress = remember(poke.id) { Animatable(0f) }
    LaunchedEffect(poke.id) {
        progress.animateTo(1f, tween(180))
        delay(accessibility?.calculateRecommendedTimeoutMillis(5000L, true, true, true) ?: 5000L)
        progress.animateTo(0f, tween(140))
        inbox.collapse(poke.id)
    }
    val collapse = stringResource(R.string.poke_collapse)
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            .widthIn(max = 420.dp).fillMaxWidth()
            .graphicsLayer {
                alpha = progress.value
                translationY = -6.dp.toPx() * (1f - progress.value)
            }
            .semantics {
                liveRegion = LiveRegionMode.Polite
                customActions = listOf(CustomAccessibilityAction(collapse) { inbox.collapseAll(); true })
            }
            .pointerInput(poke.id) {
                var distance = 0f
                detectVerticalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = { if (distance < -24.dp.toPx()) inbox.collapseAll() },
                    onVerticalDrag = { change, delta -> change.consume(); distance += delta },
                )
            },
    ) {
        key(poke.id) { PokeRow(hub, poke, preview = true) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PokeSheet(hub: ConnectionHub) {
    val inbox = hub.pokes
    if (!inbox.showingList) return
    ModalBottomSheet(onDismissRequest = inbox::close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.poke_notifications), Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { inbox.removeIf { true } }) { Text(stringResource(R.string.poke_clear_all)) }
        }
        val newestFirst = inbox.newestFirst
        val list = rememberLazyListState()
        LaunchedEffect(inbox.focusId) {
            val index = newestFirst.indexOfFirst { it.id == inbox.focusId }
            if (index >= 0) list.scrollToItem(index)
        }
        LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
            items(newestFirst, key = { it.id }) { poke ->
                PokeRow(hub, poke, preview = false)
            }
        }
    }
}

private const val CollapsedMessageLines = 4

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PokeRow(hub: ConnectionHub, poke: PendingPoke, preview: Boolean) {
    val index = hub.tabs.indexOfFirst { it.model.notificationConnection == poke.connection }
    val tab = hub.tabs.getOrNull(index) ?: return
    val canReply = poke.recipient(tab.model.notificationConnection, tab.model.snapshot) != null
    val open = if (preview) Modifier.clickable(onClickLabel = stringResource(R.string.poke_notifications)) {
        hub.pokes.open(poke.id)
    } else if (hub.pokes.focusId == poke.id) {
        Modifier.background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.large)
            .semantics { selected = true }
    } else Modifier
    Row(open.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
        Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                HomeIcon(R.drawable.ic_poke)
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 12.dp, bottom = if (preview) 12.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.poke_from, poke.sender), style = MaterialTheme.typography.titleMedium,
                maxLines = if (preview) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            if (hub.tabs.size > 1) {
                Text(connectionSwitcherLabel(hub.tabs, index), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, maxLines = if (preview) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis)
            }
            if (preview) {
                if (poke.message.isNotBlank()) Text(poke.message, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                var expanded by rememberSaveable(poke.id) { mutableStateOf(false) }
                var expandable by remember(poke.id) { mutableStateOf(false) }
                if (poke.message.isNotBlank()) SelectionContainer {
                    Text(
                        poke.message, style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (expanded) Int.MAX_VALUE else CollapsedMessageLines,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout ->
                            expandable = layout.lineCount > CollapsedMessageLines ||
                                layout.isLineEllipsized(layout.lineCount - 1)
                        },
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (expandable) {
                        TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(if (expanded) R.string.poke_less else R.string.poke_more))
                        }
                    }
                    if (canReply) {
                        TextButton(onClick = { hub.replyToPoke(poke) }, contentPadding = PaddingValues(0.dp)) {
                            Text(stringResource(R.string.poke_reply))
                        }
                    } else Text(stringResource(R.string.member_unavailable), Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (preview && canReply) {
            IconButton(onClick = { hub.replyToPoke(poke) }) {
                HomeIcon(R.drawable.ic_private_chat, stringResource(R.string.poke_reply))
            }
        }
        IconButton(onClick = { hub.pokes.dismiss(poke.id) }) {
            HomeIcon(R.drawable.ic_search_clear, stringResource(R.string.poke_dismiss, poke.sender))
        }
    }
}
