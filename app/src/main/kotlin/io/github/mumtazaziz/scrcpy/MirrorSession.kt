package io.github.mumtazaziz.scrcpy

import android.util.Log
import android.view.Surface
import io.github.mumtazaziz.scrcpy.adb.AdbConnection
import io.github.mumtazaziz.scrcpy.adb.AdbKey
import io.github.mumtazaziz.scrcpy.adb.AdbTransport
import io.github.mumtazaziz.scrcpy.media.AudioPlayer
import io.github.mumtazaziz.scrcpy.media.VideoDecoder
import io.github.mumtazaziz.scrcpy.media.VideoDecoderException
import io.github.mumtazaziz.scrcpy.media.listVideoDecoders
import io.github.mumtazaziz.scrcpy.protocol.CodecCandidate
import io.github.mumtazaziz.scrcpy.protocol.CodecNegotiation
import io.github.mumtazaziz.scrcpy.protocol.ControlMessage
import io.github.mumtazaziz.scrcpy.protocol.MediaStream
import io.github.mumtazaziz.scrcpy.protocol.ScrcpyServer
import io.github.mumtazaziz.scrcpy.protocol.ServerOptions
import io.github.mumtazaziz.scrcpy.protocol.Size
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec
import java.io.EOFException
import java.io.IOException
import kotlin.concurrent.thread

/** Everything needed to mirror one device, from the ADB connection to the decoders. Can only be started once. */
class MirrorSession(
    private val openTransport: () -> AdbTransport,
    private val loadKey: () -> AdbKey,
    private val loadServer: () -> ByteArray,
    private val options: ServerOptions,
    /** The codec to use, or null to negotiate the best one with the device. */
    private val videoCodec: VideoCodec?,
    private val turnScreenOff: Boolean,
    private val listener: Listener,
) {
    /** All methods are called from background threads, but never after [close] is called. */
    interface Listener {
        fun onAuthorizationRequired()
        fun onConnected(deviceName: String)
        fun onVideoSizeChanged(size: Size)
        fun onAudioUnavailable()

        /** The session ended by itself. [error] is null if the device just closed the connection. */
        fun onEnded(error: Exception?)
    }

    private val lock = Any()
    private var closed = false
    private var adb: AdbConnection? = null

    @Volatile
    private var server: ScrcpyServer? = null

    private val decoder = VideoDecoder(
        requestReset = { send(ControlMessage.resetVideo()) },
        onSizeChanged = { size -> notify { onVideoSizeChanged(size) } },
    )

    fun start() {
        thread(name = "mirror-session") {
            var error: Exception? = null
            try {
                run()
            } catch (_: EOFException) {
                // Disconnected
            } catch (e: Exception) {
                Log.w(TAG, "Session failed", e)
                error = e
            }
            // Must be called before closing, since nothing is notified afterwards
            notify { onEnded(error) }
            close()
        }
    }

    private fun run() {
        val key = loadKey()
        val transport = openTransport()
        // Closing the transport aborts a handshake in progress
        if (!register { pendingTransport = transport }) return transport.close()
        val adb = AdbConnection.connect(transport, key) { notify { onAuthorizationRequired() } }
        if (!register { this.adb = adb }) return adb.close()
        val binary = loadServer()
        ScrcpyServer.install(adb, binary)
        val candidates = if (videoCodec != null) listOf(CodecCandidate(videoCodec)) else negotiateCodecs(adb)
        for ((index, candidate) in candidates.withIndex()) {
            try {
                // The server deletes itself when it stops
                if (index > 0) ScrcpyServer.install(adb, binary)
                return mirror(adb, candidate, isFirst = index == 0)
            } catch (e: IOException) {
                // A codec may be advertised but not work: try the next one, unless the session was already working
                val codecFailure = e is VideoDecoderException || !decoder.hasReceivedVideo
                if (!codecFailure || index == candidates.lastIndex || synchronized(lock) { closed }) throw e
                Log.w(TAG, "Could not use $candidate", e)
            }
        }
    }

    private fun negotiateCodecs(adb: AdbConnection): List<CodecCandidate> {
        val candidates = CodecNegotiation.rank(ScrcpyServer.listVideoEncoders(adb), listVideoDecoders())
        Log.i(TAG, "Video codecs, best first: $candidates")
        return candidates
    }

    /** Only returns by throwing an exception. */
    private fun mirror(adb: AdbConnection, candidate: CodecCandidate, isFirst: Boolean) {
        decoder.prepare(candidate)
        val serverOptions = options.copy(videoCodec = candidate.codec, videoEncoder = candidate.encoder)
        ScrcpyServer.start(adb, serverOptions) { Log.i(TAG, "[server] $it") }.use { server ->
            if (!register { this.server = server }) throw EOFException()
            if (isFirst) notify { onConnected(server.deviceName) }
            if (turnScreenOff) server.send(ControlMessage.displayPower(false))
            server.audio?.let { thread(name = "audio") { playAudio(it) } }

            val codecId = server.video.readCodecId()
            if (codecId != candidate.codec.id) throw IOException("The device could not encode the video")
            while (true) server.video.readPacket(decoder)
        }
    }

    private fun playAudio(stream: MediaStream) {
        try {
            val codecId = stream.readCodecId()
            if (codecId == MediaStream.CODEC_DISABLED || codecId == MediaStream.CODEC_ERROR) {
                notify { onAudioUnavailable() }
                return
            }
            AudioPlayer().use { player ->
                while (true) stream.readPacket(player)
            }
        } catch (_: IOException) {
            // The end of the session is handled by the video thread
        } catch (e: RuntimeException) {
            // MediaCodec or AudioTrack failure: continue without audio
            Log.w(TAG, "Audio playback failed", e)
            notify { onAudioUnavailable() }
            // Keep consuming the stream, otherwise the device would abort the session
            discard(stream)
        }
    }

    private fun discard(stream: MediaStream) {
        val ignore = object : MediaStream.Listener {
            override fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean) = Unit
        }
        try {
            while (true) stream.readPacket(ignore)
        } catch (_: IOException) {
            // End of stream
        }
    }

    private var pendingTransport: AdbTransport? = null

    private inline fun register(assign: () -> Unit): Boolean = synchronized(lock) {
        if (!closed) assign()
        !closed
    }

    private inline fun notify(block: Listener.() -> Unit) {
        if (synchronized(lock) { !closed }) listener.block()
    }

    /** Send a [ControlMessage], ignored if not connected. */
    fun send(message: ByteArray) {
        server?.send(message)
    }

    /** Set or remove the output. When removed, the surface is not used anymore once this method returns. */
    fun setSurface(surface: Surface?) = decoder.setSurface(surface)

    /** Stop everything. May be called from any thread, does not block on the network. */
    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        decoder.release()
        thread(name = "mirror-close") {
            server?.close()
            (adb ?: pendingTransport)?.close()
        }
    }

    private companion object {
        const val TAG = "scrcpy"
    }
}
