package org.opents.android

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal val connectionSplitMinimumWidth = 740.dp
private val minimumSidebarWidth = 224.dp
private val minimumDetailWidth = 320.dp
private val maximumSidebarWidth = 560.dp
private val handleWidth = 32.dp
private val resizeStep = 32.dp

internal class ConnectionSplit(
    windowWidth: Dp,
    private val preferredFraction: () -> Float,
    private val onFractionChanged: (Float) -> Unit,
    private val onSave: () -> Unit,
) {
    private val availableWidth = windowWidth - handleWidth
    private val maxSidebarWidth = (availableWidth - minimumDetailWidth).coerceAtMost(maximumSidebarWidth)
    private val defaultSidebarWidth = (availableWidth * 0.45f).coerceAtMost(440.dp)
    val sidebarWidth: Dp
        get() {
            val fraction = preferredFraction()
            val width = if (fraction > 0f) availableWidth * fraction else defaultSidebarWidth
            return width.coerceIn(minimumSidebarWidth, maxSidebarWidth)
        }

    val detailWidth: Dp get() = availableWidth - sidebarWidth

    fun resize(width: Dp) {
        onFractionChanged(width.coerceIn(minimumSidebarWidth, maxSidebarWidth) / availableWidth)
    }

    fun save() = onSave()

    val fractionRange: ClosedFloatingPointRange<Float>
        get() = (minimumSidebarWidth / availableWidth)..(maxSidebarWidth / availableWidth)

    val visibleFraction: Float get() = sidebarWidth / availableWidth

    fun setFraction(fraction: Float) {
        resize(availableWidth * fraction)
        save()
    }
}

@Composable
internal fun ConnectionSplitHandle(split: ConnectionSplit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val label = stringResource(R.string.connection_sidebar_width)
    val drag = rememberDraggableState { pixels ->
        split.resize(split.sidebarWidth + with(density) { pixels.toDp() })
    }
    Box(Modifier.width(handleWidth).fillMaxHeight(), contentAlignment = Alignment.Center) {
        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(
            Modifier.fillMaxWidth().height(64.dp)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(split.visibleFraction, split.fractionRange)
                    setProgress {
                        split.setFraction(it)
                        true
                    }
                }
                .onKeyEvent {
                    if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
                    val direction = when (it.key) {
                        Key.DirectionLeft -> if (rtl) 1 else -1
                        Key.DirectionRight -> if (rtl) -1 else 1
                        else -> return@onKeyEvent false
                    }
                    split.resize(split.sidebarWidth + resizeStep * direction)
                    split.save()
                    true
                }
                .focusable()
                .draggable(
                    state = drag,
                    orientation = Orientation.Horizontal,
                    reverseDirection = rtl,
                    onDragStopped = { split.save() },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                Modifier.width(4.dp).height(32.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.outline,
            ) {}
        }
    }
}
