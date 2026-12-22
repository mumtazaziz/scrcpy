package io.github.mumtazaziz.scrcpy.protocol

import io.github.mumtazaziz.scrcpy.adb.AdbConnection
import io.github.mumtazaziz.scrcpy.adb.AdbStream
import io.github.mumtazaziz.scrcpy.adb.push
import io.github.mumtazaziz.scrcpy.adb.readFullyInto
import java.io.Closeable
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

data class ServerOptions(
    val videoCodec: VideoCodec = VideoCodec.H264,
    /** Name of the encoder component, null for the default one. */
    val videoEncoder: String? = null,
    val videoBitRate: Int = 8_000_000,
    /** Limit both the width and the height, 0 for no limit. */
    val maxSize: Int = 0,
    val maxFps: Int = 0,
    val audio: Boolean = true,
)

/** The scrcpy server running on the controlled device. Closing it stops the server, but not the ADB connection. */
class ScrcpyServer private constructor(
    private val shell: AdbStream,
    private val videoSocket: AdbStream,
    private val audioSocket: AdbStream?,
    private val controlSocket: AdbStream,
    val deviceName: String,
) : Closeable {
    val video = MediaStream(videoSocket.input)
    val audio = audioSocket?.let { MediaStream(it.input) }

    private val messages = LinkedBlockingQueue<ByteArray>()

    init {
        // Never block the UI thread on the network
        thread(name = "scrcpy-control", isDaemon = true) {
            try {
                while (true) {
                    // Send all pending messages at once: each write waits for the previous one to be acknowledged
                    val batch = mutableListOf(messages.take())
                    messages.drainTo(batch)
                    val stop = batch.indexOfFirst { it === STOP }
                    val data = (if (stop < 0) batch else batch.subList(0, stop)).fold(ByteArray(0), ByteArray::plus)
                    if (data.isNotEmpty()) controlSocket.output.write(data)
                    if (stop >= 0) break
                }
            } catch (_: IOException) {
                // The end of the session is detected by the video stream
            }
        }
    }

    /** Send a [ControlMessage] asynchronously. */
    fun send(message: ByteArray) {
        messages.add(message)
    }

    override fun close() {
        messages.add(STOP)
        // The server stops when its sockets are closed, then restores the device state
        listOfNotNull(controlSocket, audioSocket, videoSocket, shell).forEach { it.close() }
    }

    companion object {
        /** Must match the version of the server binary, see scripts/build-server.sh. */
        const val VERSION = "5.1"

        private const val REMOTE_PATH = "/data/local/tmp/scrcpy-server.jar"
        private const val BASE_COMMAND = "CLASSPATH=$REMOTE_PATH app_process / com.genymobile.scrcpy.Server $VERSION"
        private const val DEVICE_NAME_LENGTH = 64
        private const val START_ATTEMPTS = 400
        private const val START_RETRY_DELAY_MS = 100L

        private val STOP = ByteArray(0)

        internal fun buildCommand(scid: String, options: ServerOptions): String = buildList {
            add(BASE_COMMAND)
            add("scid=$scid")
            add("log_level=info")
            // The server listens, and we connect to its local sockets directly via ADB
            add("tunnel_forward=true")
            add("clipboard_autosync=false")
            add("video_codec=${options.videoCodec.option}")
            options.videoEncoder?.let { add("video_encoder=$it") }
            add("video_bit_rate=${options.videoBitRate}")
            if (options.maxSize > 0) add("max_size=${options.maxSize}")
            if (options.maxFps > 0) add("max_fps=${options.maxFps}")
            if (!options.audio) add("audio=false")
        }.joinToString(" ")

        /** Upload the server [binary] to the device, required before the other methods. The server deletes it when it stops. */
        fun install(adb: AdbConnection, binary: ByteArray) = adb.push(binary, REMOTE_PATH)

        /** List the video encoders of the device. */
        fun listVideoEncoders(adb: AdbConnection): List<CodecComponent> {
            // Without cleanup, to keep the binary for the actual session
            val output = adb.open("shell:$BASE_COMMAND list_encoders=true cleanup=false").use { it.input.bufferedReader().readText() }
            return CodecNegotiation.parseEncoders(output)
        }

        /** Start the server and connect to it. */
        fun start(adb: AdbConnection, options: ServerOptions, log: (String) -> Unit = {}): ScrcpyServer {
            val scid = "%08x".format(SecureRandom().nextInt() and Int.MAX_VALUE)
            val opened = mutableListOf<AdbStream>()
            try {
                val shell = adb.open("shell:" + buildCommand(scid, options)).also(opened::add)
                val output = ServerOutput(shell, log)

                val socketName = "localabstract:scrcpy_$scid"
                // The order is significant: video, audio, control
                val video = connectFirst(adb, socketName, output).also(opened::add)
                video.input.readFullyInto(ByteArray(1)) // dummy byte sent on the first socket
                val audio = if (options.audio) adb.open(socketName).also(opened::add) else null
                val control = adb.open(socketName).also(opened::add)

                val name = ByteArray(DEVICE_NAME_LENGTH)
                video.input.readFullyInto(name)
                return ScrcpyServer(shell, video, audio, control, String(name).substringBefore('\u0000'))
            } catch (e: Exception) {
                opened.forEach { it.close() }
                throw e
            }
        }

        /** The server needs some time to start before listening. */
        private fun connectFirst(adb: AdbConnection, socketName: String, output: ServerOutput): AdbStream {
            var attempts = START_ATTEMPTS
            while (true) {
                try {
                    return adb.open(socketName)
                } catch (e: IOException) {
                    if (output.isFinished) throw IOException("The server failed to start on the device:\n${output.tail()}", e)
                    if (--attempts == 0) throw IOException("The server did not start in time\n${output.tail()}", e)
                }
                Thread.sleep(START_RETRY_DELAY_MS)
            }
        }
    }

    /** Consumes the server logs, keeping the last lines to report errors. */
    private class ServerOutput(shell: AdbStream, log: (String) -> Unit) {
        private val lines = ArrayDeque<String>()
        private val reader = thread(name = "scrcpy-log", isDaemon = true) {
            shell.input.bufferedReader().forEachLine { line ->
                log(line)
                synchronized(lines) {
                    lines.addLast(line)
                    if (lines.size > 10) lines.removeFirst()
                }
            }
        }

        val isFinished get() = !reader.isAlive

        fun tail() = synchronized(lines) { lines.joinToString("\n") }
    }
}
