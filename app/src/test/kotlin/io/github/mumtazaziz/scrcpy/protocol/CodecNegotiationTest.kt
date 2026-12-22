package io.github.mumtazaziz.scrcpy.protocol

import io.github.mumtazaziz.scrcpy.protocol.VideoCodec.AV1
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec.H264
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec.H265
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec.VP8
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec.VP9
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodecNegotiationTest {
    private fun hw(codec: VideoCodec) = CodecComponent(codec, "hw.$codec", true)
    private fun sw(codec: VideoCodec) = CodecComponent(codec, "sw.$codec", false)
    private fun rank(encoders: List<CodecComponent>, decoders: List<CodecComponent>) =
        CodecNegotiation.rank(encoders, decoders).map { it.codec }

    @Test
    fun parseEncoders() {
        val output = """
            [server] INFO: Device: [Google] google Pixel (Android 15)
            [server] List of video encoders:
                --video-codec=h264 --video-encoder=c2.exynos.h264.encoder         (hw) [vendor]
                --video-codec=h264 --video-encoder=OMX.google.h264.encoder        (sw) (alias for c2.android.avc.encoder)
                --video-codec=av1 --video-encoder=c2.google.av1.encoder           (hybrid) [vendor]
                --video-codec=h266 --video-encoder=c2.future.encoder              (hw)
            [server] List of audio encoders:
                --audio-codec=opus --audio-encoder=c2.android.opus.encoder        (sw)
        """.trimIndent().replace("\n", "\r\n")
        assertEquals(
            listOf(
                CodecComponent(H264, "c2.exynos.h264.encoder", true),
                CodecComponent(H264, "OMX.google.h264.encoder", false),
                CodecComponent(AV1, "c2.google.av1.encoder", false),
            ),
            CodecNegotiation.parseEncoders(output),
        )
    }

    @Test
    fun parseEncodersBeforeAndroid10() = assertEquals(
        listOf(CodecComponent(H264, "OMX.qcom.video.encoder.avc", true), CodecComponent(H265, "OMX.google.hevc.encoder", false)),
        CodecNegotiation.parseEncoders(
            "    --video-codec=h264 --video-encoder=OMX.qcom.video.encoder.avc\n" +
                "    --video-codec=h265 --video-encoder=OMX.google.hevc.encoder\n",
        ),
    )

    @Test
    fun hardwareNames() {
        assertTrue(CodecNegotiation.isHardwareName("OMX.qcom.video.decoder.avc"))
        assertFalse(CodecNegotiation.isHardwareName("c2.android.avc.decoder"))
        assertFalse(CodecNegotiation.isHardwareName("OMX.SEC.avc.sw.dec"))
    }

    @Test
    fun hardwareOnBothSidesFirst() = assertEquals(
        // H264 is the only one accelerated on both sides, then encoder only, then decoder only, then none
        listOf(H264, H265, AV1, VP9),
        rank(listOf(sw(AV1), hw(H264), hw(H265), sw(VP9), sw(VP8)), listOf(hw(AV1), hw(H264), sw(H265), sw(VP9))),
    )

    @Test
    fun bestCompressionWhenEverythingIsAccelerated() =
        assertEquals(listOf(H265, AV1, H264, VP9, VP8), rank(VideoCodec.entries.map(::hw), VideoCodec.entries.map(::hw)))

    @Test
    fun cheapestCodecInSoftware() =
        assertEquals(listOf(H264, VP8, H265, VP9, AV1), rank(VideoCodec.entries.map(::sw), VideoCodec.entries.map(::sw)))

    @Test
    fun hardwareComponentsAreSelected() = assertEquals(
        listOf(CodecCandidate(H265, "hw.H265", "hw.H265")),
        CodecNegotiation.rank(listOf(sw(H265), hw(H265)), listOf(sw(H265), hw(H265))),
    )

    @Test
    fun fallback() = assertEquals(listOf(CodecCandidate(H264)), CodecNegotiation.rank(emptyList(), VideoCodec.entries.map(::hw)))
}
