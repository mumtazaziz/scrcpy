package io.github.mumtazaziz.scrcpy.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import io.github.mumtazaziz.scrcpy.protocol.CodecComponent
import io.github.mumtazaziz.scrcpy.protocol.CodecNegotiation
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec

/** List the video decoders of this device, in the system order of preference. */
fun listVideoDecoders(): List<CodecComponent> {
    val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
    return VideoCodec.entries.flatMap { codec ->
        decoders.filter { info ->
            info.supportedTypes.any { it.equals(codec.mimeType, ignoreCase = true) } &&
                // Reserved for protected content
                !info.getCapabilitiesForType(codec.mimeType)
                    .isFeatureRequired(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback)
        }.map { info ->
            val hardware = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else CodecNegotiation.isHardwareName(info.name)
            CodecComponent(codec, info.name, hardware)
        }
    }
}
