package io.github.mumtazaziz.scrcpy.protocol

/** [startsOnKeyFrame] if a decoder may be started without codec-specific data. */
enum class VideoCodec(val id: Int, val option: String, val mimeType: String, val startsOnKeyFrame: Boolean = false) {
    H264(0x68323634, "h264", "video/avc"),
    H265(0x68323635, "h265", "video/hevc"),
    AV1(0x00617631, "av1", "video/av01", startsOnKeyFrame = true),
    VP8(0x00767038, "vp8", "video/x-vnd.on2.vp8", startsOnKeyFrame = true),
    VP9(0x00767039, "vp9", "video/x-vnd.on2.vp9", startsOnKeyFrame = true),
}

/** A video encoder or decoder component. */
data class CodecComponent(val codec: VideoCodec, val name: String, val isHardware: Boolean)

/** A codec to use, with the preferred encoder and decoder, or null to let each device select its default one. */
data class CodecCandidate(val codec: VideoCodec, val encoder: String? = null, val decoder: String? = null)

/** Selects the video codec from the encoders of the controlled device and the decoders of this one. */
object CodecNegotiation {
    // Best compression first, but AV1 after H265, because its hardware encoders are recent and less proven for realtime
    private val HARDWARE_PREFERENCE = listOf(VideoCodec.H265, VideoCodec.AV1, VideoCodec.H264, VideoCodec.VP9, VideoCodec.VP8)

    // Cheapest first, when at least one side must use the CPU
    private val SOFTWARE_PREFERENCE = listOf(VideoCodec.H264, VideoCodec.VP8, VideoCodec.H265, VideoCodec.VP9, VideoCodec.AV1)

    private val ENCODER_LINE = Regex("""--video-codec=(\w+)\s+--video-encoder=([\w.\-]+)(?:\s+\((hw|sw|hybrid)\))?""")

    /** Parse the output of the server started with `list_encoders=true`. */
    fun parseEncoders(output: String): List<CodecComponent> = ENCODER_LINE.findAll(output).mapNotNull { match ->
        val (option, name, type) = match.destructured
        val codec = VideoCodec.entries.find { it.option == option } ?: return@mapNotNull null
        // The type is not available before Android 10
        CodecComponent(codec, name, if (type.isEmpty()) isHardwareName(name) else type == "hw")
    }.toList()

    /** Guess from the naming convention, for the versions of Android which do not expose this information. */
    fun isHardwareName(name: String): Boolean {
        val lower = name.lowercase()
        return listOf("omx.google.", "c2.android.", "c2.google.").none(lower::startsWith) &&
            !lower.contains(".sw.") && !lower.endsWith(".sw") && !lower.contains("ffmpeg")
    }

    /**
     * Rank the codecs supported by both devices, best first:
     *  1. hardware-accelerated on both sides;
     *  2. only on the encoder side: encoding in software is much more expensive than decoding;
     *  3. only on the decoder side;
     *  4. not at all.
     *
     * If nothing is known to be supported, only return H.264, which every device should support.
     */
    fun rank(encoders: List<CodecComponent>, decoders: List<CodecComponent>): List<CodecCandidate> {
        class Pair(val encoder: CodecComponent, val decoder: CodecComponent) {
            val tier = (if (encoder.isHardware) 0 else 2) + (if (decoder.isHardware) 0 else 1)
            val preference = (if (tier == 0) HARDWARE_PREFERENCE else SOFTWARE_PREFERENCE).indexOf(encoder.codec)
        }

        // Among the components for the same codec, the system order is an order of preference
        fun List<CodecComponent>.best(codec: VideoCodec) =
            filter { it.codec == codec }.let { all -> all.firstOrNull { it.isHardware } ?: all.firstOrNull() }

        return VideoCodec.entries
            .mapNotNull { codec -> Pair(encoders.best(codec) ?: return@mapNotNull null, decoders.best(codec) ?: return@mapNotNull null) }
            .sortedWith(compareBy(Pair::tier, Pair::preference))
            .map { CodecCandidate(it.encoder.codec, it.encoder.name, it.decoder.name) }
            .ifEmpty { listOf(CodecCandidate(VideoCodec.H264)) }
    }
}
