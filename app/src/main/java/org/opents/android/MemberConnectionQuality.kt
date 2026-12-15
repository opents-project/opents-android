package org.opents.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import uniffi.opents_core.ConnectionQuality
import uniffi.opents_core.RoomMember

@Composable
internal fun rememberMemberQuality(
    model: ConnectionModel,
    member: RoomMember,
    generation: ULong?,
    roomId: ULong? = null,
): ConnectionQuality? {
    val state = model.snapshot
    val ready = state != null && !state.reconnecting && state.currentRoom != null &&
        state.audioGeneration == generation
    var sample by remember(model, generation, member.clientId, member.databaseId, member.uid, roomId, ready) {
        mutableStateOf<ConnectionQuality?>(null)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, model, generation, member.clientId, member.databaseId, member.uid, roomId, ready) {
        if (!ready || generation == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                sample = model.memberQuality(member, generation, roomId)
                delay(1_000)
            }
        }
    }
    return sample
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
internal fun MemberQualityFields(member: RoomMember, quality: ConnectionQuality?, modifier: Modifier = Modifier) {
    val owner = if (member.isSelf) stringResource(R.string.member_quality_this_client) else member.name
    val jitter = quality?.deviationMs?.takeIf { it.isFinite() }?.let {
        stringResource(R.string.member_quality_milliseconds, decimal(it, 1))
    }
    val rows = listOf(
        R.string.member_quality_owner to owner,
        R.string.member_quality_ping to memberPing(quality),
        R.string.member_quality_jitter to (jitter ?: "—"),
        R.string.member_quality_in_loss to (loss(quality?.incomingLoss) ?: "—"),
        R.string.member_quality_out_loss to (loss(quality?.outgoingLoss) ?: "—"),
        R.string.member_quality_receive to memberRate(quality?.incomingBytesPerSecond),
        R.string.member_quality_send to memberRate(quality?.outgoingBytesPerSecond),
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { (label, value) ->
            Text(stringResource(R.string.member_quality_field, stringResource(label), value),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
        }
    }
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
