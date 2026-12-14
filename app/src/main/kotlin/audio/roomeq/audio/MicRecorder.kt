// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

data class MicInput(
    val id: Int,
    val name: String,
    /** Short device-type label shown when several inputs share a product name. */
    val typeLabel: String,
    /** USB product string. Empty when Android did not provide one. */
    val productName: String,
    val usb: Boolean,
    val sampleRates: List<Int>,
)

class Capture(
    val samples: DoubleArray,
    val sampleRate: Int,
    val sourceName: String,
)

class MicRecorder(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    @Volatile
    private var stopRequested = false

    fun inputs(): List<MicInput> {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val selected = selectMeasurementDevices(devices)
        val listed = selected.map { device ->
            val product = device.productName?.toString()?.trim().orEmpty()
            val typeLabel = typeName(device.type)
            MicInput(
                id = device.id,
                name = product.ifBlank { typeLabel },
                typeLabel = typeLabel,
                productName = product,
                usb = isUsbInput(device.type),
                sampleRates = device.sampleRates.toList(),
            )
        }.sortedWith(compareByDescending<MicInput> { it.usb }.thenBy { it.name })
        return listed.map { input ->
            val duplicates = listed.count { it.name == input.name }
            if (duplicates > 1 && input.name != input.typeLabel) {
                input.copy(name = "${input.name} · ${input.typeLabel}")
            } else {
                input
            }
        }
    }

    fun requestStop() {
        stopRequested = true
    }

    fun record(deviceId: Int, sampleRate: Int, durationMs: Long): Capture {
        stopRequested = false
        val device = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == deviceId }
            ?: throw IllegalStateException("The selected microphone is no longer connected")
        val opened = open(sampleRate)
        val total = (durationMs * opened.sampleRate / 1000L).toInt()
        val out = DoubleArray(total)
        var got = 0
        try {
            if (opened.record.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("Could not open the microphone")
            }
            if (!opened.record.setPreferredDevice(device)) {
                throw IllegalStateException("Could not select that microphone. Disconnect it and connect it again.")
            }
            opened.record.startRecording()
            val buffer = ShortArray(opened.readShorts)
            val stride = opened.channels
            while (got < total && !stopRequested) {
                val frames = minOf((buffer.size / stride), total - got)
                val read = opened.record.read(buffer, 0, frames * stride)
                if (read < 0) throw IllegalStateException("Microphone read failed ($read)")
                var i = 0
                while (i + stride <= read && got < total) {
                    val sample = if (stride == 2) {
                        (buffer[i] + buffer[i + 1]) / 65536.0
                    } else {
                        buffer[i] / 32768.0
                    }
                    out[got++] = sample
                    i += stride
                }
            }
        } finally {
            try {
                opened.record.stop()
            } catch (_: Exception) {
            }
            opened.record.release()
        }
        return Capture(
            samples = if (got == total) out else out.copyOf(got),
            sampleRate = opened.sampleRate,
            sourceName = opened.sourceName,
        )
    }

    private fun open(sampleRate: Int): Opened {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        var failure: Exception? = null
        for (source in sources) {
            for (channels in intArrayOf(1, 2)) {
                try {
                    return build(sampleRate, source, channels)
                } catch (e: Exception) {
                    failure = e
                }
            }
        }
        throw failure ?: IllegalStateException("Could not open the microphone")
    }

    private fun build(sampleRate: Int, source: Int, channels: Int): Opened {
        val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw IllegalStateException("Sample rate $sampleRate is not supported")
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(mask)
            .build()
        val record = AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(format)
            .setBufferSizeInBytes(min * 4)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("Microphone did not initialise")
        }
        val readShorts = (min / 2 / channels * channels).coerceAtLeast(channels * 256)
        return Opened(record, sampleRate, channels, sourceName(source), readShorts)
    }

    private data class Opened(
        val record: AudioRecord,
        val sampleRate: Int,
        val channels: Int,
        val sourceName: String,
        val readShorts: Int,
    )
}

fun preferredSampleRate(input: MicInput): Int {
    val rates = input.sampleRates
    if (rates.isEmpty() || 48_000 in rates) return 48_000
    if (44_100 in rates) return 44_100
    return rates.first()
}

/**
 * Prefer a site-local IPv4 on the active network. If the LAN uses a non-RFC1918
 * range (for example CGNAT), take any routable IPv4 on that network instead.
 */
fun lanIpv4(context: Context): String? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    val active = manager.activeNetwork?.let { manager.getLinkProperties(it) }
    val fromActive = pickIpv4(
        active?.linkAddresses?.asSequence()?.map { it.address }.orEmpty(),
    )
    if (fromActive != null) return fromActive
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
    val fallback = ArrayList<Inet4Address>()
    for (iface in interfaces) {
        if (!iface.isUp || iface.isLoopback) continue
        for (address in iface.inetAddresses) {
            if (address is Inet4Address) fallback += address
        }
    }
    return pickIpv4(fallback.asSequence())
}

/**
 * Address advertised in the Music Assistant URL. The sweep server binds every
 * interface. The URL carries a host that Music Assistant can open a TCP
 * connection to. That is the phone's LAN address, or [advertiseHost] when the
 * device address is not reachable (emulator QEMU NAT). Loopback is never
 * advertised: Music Assistant would fetch from itself and find nothing to play.
 */
data class SweepEndpoint(
    val bindAddress: InetAddress,
    val urlHost: String,
    val preferredPort: Int,
)

fun sweepEndpoint(context: Context, advertiseHost: String? = null): SweepEndpoint {
    val override = advertiseHost?.trim().orEmpty()
    val lan = override.ifEmpty { lanIpv4(context) }
        ?: throw IllegalStateException("The phone has no LAN address. Connect it to Wi-Fi.")
    if (lan.startsWith("127.")) {
        throw IllegalStateException(
            "Music Assistant cannot download the sweep from $lan. Use the phone's LAN address.",
        )
    }
    if (override.isEmpty() && isEmulator() && lan.startsWith("10.0.2.")) {
        throw IllegalStateException(
            "The emulator NAT address $lan is not reachable from Music Assistant. " +
                "Set the sweep host to this computer's LAN address and run " +
                "adb forward tcp:$EMULATOR_SWEEP_PORT tcp:$EMULATOR_SWEEP_PORT.",
        )
    }
    val preferredPort = if (isEmulator()) EMULATOR_SWEEP_PORT else 0
    return SweepEndpoint(
        bindAddress = InetAddress.getByName("0.0.0.0"),
        urlHost = lan,
        preferredPort = preferredPort,
    )
}

fun isEmulator(): Boolean {
    val fingerprint = Build.FINGERPRINT
    return fingerprint.startsWith("generic") ||
        fingerprint.startsWith("unknown") ||
        Build.MODEL.contains("google_sdk", ignoreCase = true) ||
        Build.MODEL.contains("Emulator", ignoreCase = true) ||
        Build.MODEL.contains("Android SDK", ignoreCase = true) ||
        Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
        Build.MANUFACTURER.contains("Genymotion", ignoreCase = true) ||
        Build.HARDWARE.contains("goldfish") ||
        Build.HARDWARE.contains("ranchu") ||
        Build.PRODUCT.contains("sdk") ||
        Build.PRODUCT.contains("emulator")
}

const val EMULATOR_SWEEP_PORT = 18765

private fun pickIpv4(addresses: Sequence<InetAddress>): String? {
    val usable = addresses
        .filterIsInstance<Inet4Address>()
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
        .toList()
    return usable.firstOrNull { it.isSiteLocalAddress }?.hostAddress
        ?: usable.firstOrNull()?.hostAddress
}

/**
 * Measurement inputs only: every USB microphone, every wired headset (analogue
 * iMM-6), and at most one built-in microphone. Telephony, remote-submix, and
 * other internal routes are omitted.
 */
internal fun selectMeasurementDevices(devices: Array<AudioDeviceInfo>): List<AudioDeviceInfo> {
    val usb = devices.filter { isUsbInput(it.type) }
    val wired = devices.filter { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
    val builtin = devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    return buildList {
        addAll(usb)
        addAll(wired)
        if (builtin != null) add(builtin)
    }
}

internal fun isUsbInput(type: Int): Boolean {
    return type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
}

private fun typeName(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB microphone"
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in microphone"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
    else -> "Input $type"
}

private fun sourceName(source: Int): String = when (source) {
    MediaRecorder.AudioSource.UNPROCESSED -> "unprocessed"
    MediaRecorder.AudioSource.VOICE_RECOGNITION -> "voice recognition"
    else -> "microphone"
}
