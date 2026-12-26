package org.opents.android

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.delay
import uniffi.opents_core.ConnectionQuality
import uniffi.opents_core.RoomMember

internal class MemberQualityMonitor {
    var latest by mutableStateOf<ConnectionQuality?>(null)
        private set
    val history = QualityHistory()
    var revision by mutableLongStateOf(0L)
        private set

    fun observe(value: ConnectionQuality?) {
        latest = value
        if (history.observe(
            QualitySample(value?.pingMs, value?.deviationMs, value?.incomingLoss, value?.outgoingLoss),
            SystemClock.elapsedRealtime(),
        )) revision++
    }
}

@Composable
internal fun rememberMemberQuality(
    model: ConnectionModel,
    member: RoomMember,
    generation: ULong?,
    roomId: ULong? = null,
): MemberQualityMonitor {
    val state = model.snapshot
    val ready = state != null && !state.reconnecting && state.currentRoom != null &&
        state.audioGeneration == generation
    val monitor = remember(model, generation, member.clientId, member.databaseId, member.uid, roomId, ready) {
        MemberQualityMonitor()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model, generation, member.clientId, member.databaseId, member.uid, roomId, ready) {
        if (!ready || generation == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                monitor.observe(model.memberQuality(member, generation, roomId))
                delay(1_000)
            }
        }
    }
    return monitor
}

@Composable
internal fun memberPing(quality: ConnectionQuality?) =
    quality?.pingMs?.takeIf { it.isFinite() }?.let {
        memberPingLabel(it)
    } ?: "—"

@Composable
internal fun memberPingLabel(milliseconds: Double): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val number = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    return stringResource(R.string.member_quality_milliseconds, number.format(milliseconds))
}

internal fun memberSummaryLoss(quality: ConnectionQuality?): String? =
    listOfNotNull(quality?.incomingLoss, quality?.outgoingLoss)
        .filter { it.isFinite() }.maxOrNull()?.takeIf { it > 0.01f }?.let(::loss)

@Composable
internal fun MemberQualityFields(member: RoomMember, monitor: MemberQualityMonitor, modifier: Modifier = Modifier) {
    val owner = if (member.isSelf) stringResource(R.string.member_quality_this_client) else member.name
    val quality = monitor.latest
    val samples = remember(monitor, monitor.revision) { monitor.history.samples }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    var copied by remember(monitor) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QualityField(R.string.member_quality_owner, owner)
        Metric(R.string.member_quality_ping, samples.map { it.ping }, colors.primary)
        Metric(R.string.quality_history_deviation, samples.map { it.variation }, colors.tertiary)
        Metric(R.string.member_quality_in_loss, samples.map { it.incoming }, colors.secondary, loss = true)
        Metric(R.string.member_quality_out_loss, samples.map { it.outgoing }, colors.primary, loss = true)
        Text(stringResource(R.string.quality_history_note), style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant)
        OutlinedButton(
            enabled = samples.any { it.available },
            onClick = {
                monitor.history.diagnostics()?.let {
                    copyPublicText(context, R.string.quality_history_copy, it)
                    copied = true
                }
            },
        ) {
            Text(stringResource(if (copied) R.string.quality_history_copied else R.string.quality_history_copy))
        }
        QualityField(R.string.member_quality_receive, memberRate(quality?.incomingBytesPerSecond))
        QualityField(R.string.member_quality_send, memberRate(quality?.outgoingBytesPerSecond))
    }
}

@Composable
private fun QualityField(label: Int, value: String) {
    Text(stringResource(R.string.member_quality_field, stringResource(label), value),
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
}

@Composable
private fun Metric(label: Int, values: List<Double?>, color: Color, loss: Boolean = false) {
    QualityField(label, values.lastOrNull()?.let { metricValue(it, loss) } ?: "—")
    val peak = values.filterNotNull().maxOrNull() ?: return
    val description = stringResource(R.string.quality_history_peak, metricValue(peak, loss))
    Canvas(
        Modifier.fillMaxWidth().height(32.dp)
            .background(color.copy(alpha = 0.08f), RoundedCornerShape(6.dp))
            .padding(horizontal = 4.dp, vertical = 3.dp)
            .semantics { contentDescription = description },
    ) {
        val step = size.width / (QualityHistory.CAPACITY - 1)
        var previous: Offset? = null
        values.forEachIndexed { i, value ->
            if (value == null) {
                previous = null
            } else {
                val point = Offset(
                    size.width - (values.lastIndex - i) * step,
                    size.height * (1f - if (peak > 0) (value / peak).toFloat() else 0f),
                )
                previous?.let { drawLine(color, it, point, strokeWidth = 1.7.dp.toPx()) }
                if (previous == null || i == values.lastIndex) drawCircle(color, 2.dp.toPx(), point)
                previous = point
            }
        }
    }
}

@Composable
private fun metricValue(value: Double, loss: Boolean): String = if (loss) {
    NumberFormat.getPercentInstance().apply { maximumFractionDigits = 2 }.format(value / 100)
} else {
    stringResource(R.string.member_quality_milliseconds, decimal(value, 1))
}

@Composable
private fun memberRate(bytes: ULong?): String = bytes?.let {
    stringResource(R.string.member_quality_bytes_per_second, NumberFormat.getIntegerInstance().format(it.toString().toBigInteger()))
} ?: "—"

private fun loss(value: Float?): String? = value?.takeIf { it.isFinite() }?.let {
    NumberFormat.getPercentInstance().apply { maximumFractionDigits = 2 }.format(it.toDouble())
}

private fun decimal(value: Double, fractionDigits: Int): String =
    NumberFormat.getNumberInstance().apply { maximumFractionDigits = fractionDigits }.format(value)
