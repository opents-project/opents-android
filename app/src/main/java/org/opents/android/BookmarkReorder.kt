package org.opents.android

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal class BookmarkReorderState {
    val handles = mutableMapOf<String, Rect>()
    var coordinates: LayoutCoordinates? = null
    var source by mutableStateOf<String?>(null)
    var target by mutableStateOf<BookmarkDropDestination?>(null)
    var pointerY = 0f

    fun reset() {
        source = null
        target = null
    }
}

@Composable
internal fun rememberBookmarkReorderState(): BookmarkReorderState = remember { BookmarkReorderState() }

@Composable
internal fun BookmarkDragHandle(
    key: String,
    state: BookmarkReorderState,
    orderActions: List<CustomAccessibilityAction>,
) {
    DisposableEffect(key, state) { onDispose { state.handles.remove(key) } }
    Box(Modifier.size(48.dp).onGloballyPositioned { coordinates ->
        state.handles[key] = coordinates.boundsInWindow()
    }.semantics(mergeDescendants = true) {
        if (orderActions.isNotEmpty()) customActions = orderActions
    }, contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_bookmark_reorder), stringResource(R.string.bookmark_drag_to_reorder))
    }
}

@Composable
internal fun bookmarkReorderGesture(
    state: BookmarkReorderState,
    list: LazyListState,
    library: BookmarkLibrary,
    onDrop: (String, BookmarkDropDestination) -> Unit,
): Modifier {
    val currentLibrary by rememberUpdatedState(library)
    val commit by rememberUpdatedState(onDrop)
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    val maxStep = with(LocalDensity.current) { 15.dp.toPx() }
    fun resolveTarget(source: String) {
        val layout = list.layoutInfo
        val y = state.pointerY + layout.viewportStartOffset
        val rows = layout.visibleItemsInfo
        val hovered = rows.firstOrNull { y >= it.offset && y < it.offset + it.size }
            ?: rows.firstOrNull()?.takeIf { y < it.offset }
            ?: rows.lastOrNull()
            ?: return
        val key = hovered.key as? String ?: return
        val fraction = ((y - hovered.offset) / hovered.size).coerceIn(0f, 1f)
        bookmarkDragTarget(currentLibrary, source, key, fraction)?.let { state.target = it }
    }

    val targetResolver by rememberUpdatedState(::resolveTarget)
    val source = state.source
    LaunchedEffect(source, list, edge, maxStep) {
        if (source == null) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val height = state.coordinates?.size?.height ?: continue
            val y = state.pointerY
            val zone = minOf(edge, height / 2f)
            if (zone == 0f) continue
            val speed = when {
                y < zone -> -((zone - y) / zone).coerceAtMost(1f) * maxStep
                y > height - zone -> ((y - height + zone) / zone).coerceAtMost(1f) * maxStep
                else -> 0f
            }
            if (speed != 0f && list.scrollBy(speed) != 0f) targetResolver(source)
        }
    }

    return Modifier
        .onGloballyPositioned { state.coordinates = it }
        .pointerInput(state, list) {
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val coordinates = state.coordinates?.takeIf { it.isAttached } ?: return@awaitEachGesture
                    val location = coordinates.localToWindow(down.position)
                    val key = list.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
                        (item.key as? String)?.takeIf { state.handles[it]?.contains(location) == true }
                    } ?: return@awaitEachGesture
                    val touchSlop = viewConfiguration.touchSlop
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        change.consume()
                        if (!change.pressed) {
                            state.target?.takeIf { state.source == key }?.let { commit(key, it) }
                            break
                        }
                        if (state.source == null &&
                            (change.position - down.position).getDistance() >= touchSlop) state.source = key
                        if (state.source == key) {
                            state.pointerY = change.position.y
                            targetResolver(key)
                        }
                    }
                    state.reset()
                }
            } finally {
                state.reset()
            }
        }
}

internal fun bookmarkDragTarget(
    library: BookmarkLibrary,
    source: String,
    hoveredKey: String,
    fraction: Float,
): BookmarkDropDestination? {
    if (source == hoveredKey) return null
    val root = library.root
    val bookmark = library.bookmarks.firstOrNull { BookmarkRow.Server(it).key == hoveredKey }
    val groupName = root.filterIsInstance<BookmarkRow.Folder>()
        .firstOrNull { it.key == hoveredKey || "empty:${it.name}" == hoveredKey }?.name
        ?: bookmark?.folder?.takeIf(String::isNotBlank)
    val groupKey = groupName?.let { BookmarkRow.Folder(it).key }
    if (groupKey == source) return null
    val sourceIsGroup = root.any { it is BookmarkRow.Folder && it.key == source }
    val rootKey = groupKey ?: hoveredKey
    val rootIndex = root.indexOfFirst { it.key == rootKey }
    if (rootIndex < 0) return null

    fun rootTarget(after: Boolean): BookmarkDropDestination {
        val anchor = root.asSequence().drop(rootIndex + if (after) 1 else 0)
            .firstOrNull { it.key != source }?.key
        return BookmarkDropDestination.RootBefore(anchor)
    }

    if (groupName == null || sourceIsGroup) return rootTarget(after = fraction >= 0.5f)
    val members = library.members(groupName)
    fun groupTarget(beforeIndex: Int): BookmarkDropDestination {
        val anchor = members.asSequence().drop(beforeIndex)
            .firstOrNull { BookmarkRow.Server(it).key != source }?.id
        return BookmarkDropDestination.GroupBefore(groupName, anchor)
    }
    if (hoveredKey == groupKey) {
        if (fraction < 0.25f) return rootTarget(after = false)
        if (fraction > 0.75f && members.isEmpty()) return rootTarget(after = true)
        return groupTarget(beforeIndex = 0)
    }
    if (bookmark == null) return groupTarget(beforeIndex = 0)
    val memberIndex = members.indexOf(bookmark)
    if (memberIndex == members.lastIndex && fraction > 0.75f) return rootTarget(after = true)
    return groupTarget(beforeIndex = memberIndex + if (fraction >= 0.5f) 1 else 0)
}
