package org.opents.android

import android.media.AudioDeviceInfo
import android.media.AudioRouting

internal data class VoiceRoutes(val input: Int?, val output: Int?)

// Samples only a live stream. An older audio job can finish after its replacement starts.
internal class StreamRoute {
    private var stream: AudioRouting? = null

    @Synchronized fun attach(current: AudioRouting) { stream = current }

    @Synchronized fun detach(current: AudioRouting) {
        if (stream === current) stream = null
    }

    @Synchronized fun deviceName(): String? = stream?.routedDevice?.productName?.toString()

    @Synchronized fun deviceType(): Int? = stream?.routedDevice?.type
}

internal fun routeLabel(type: Int?): Int = when (type) {
    null -> R.string.route_unreported
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> R.string.route_microphone
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> R.string.route_earpiece
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> R.string.route_speaker
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> R.string.route_wired
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> R.string.route_usb
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> R.string.route_bluetooth_call
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> R.string.route_bluetooth_media
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> R.string.route_bluetooth_le
    AudioDeviceInfo.TYPE_HEARING_AID -> R.string.route_hearing_aid
    else -> R.string.route_other
}
