package io.github.mumtazaziz.scrcpy.adb

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** A bidirectional byte pipe to an adb daemon. Reads and writes may happen concurrently, but not two of the same kind. */
interface AdbTransport : Closeable {
    fun readFully(buffer: ByteArray)

    fun write(message: AdbMessage)

    /** Upgrade the connection to TLS, as requested by the device for wireless debugging. */
    fun startTls(key: AdbKey) {
        throw IOException("TLS is not supported on this transport")
    }

    /** Set the maximum time a read may block, 0 for no limit. May be ignored if not supported. */
    fun setReadTimeout(millis: Int) {}
}

class TcpTransport(address: HostPort) : AdbTransport {
    private val socket = Socket()
    private var input: InputStream
    private var output: OutputStream

    init {
        try {
            socket.connect(InetSocketAddress(address.host, address.port), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            output = socket.getOutputStream()
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    override fun readFully(buffer: ByteArray) = input.readFullyInto(buffer)

    override fun write(message: AdbMessage) {
        // A single write, so that small messages fit in a single segment/TLS record
        output.write(message.encodeHeader() + message.payload)
        output.flush()
    }

    override fun startTls(key: AdbKey) {
        val tls = AdbTls.connect(input, output, key)
        input = tls.input
        output = tls.output
    }

    override fun setReadTimeout(millis: Int) {
        socket.soTimeout = millis
    }

    override fun close() = socket.close()

    companion object {
        const val CONNECT_TIMEOUT_MS = 10_000
    }
}

internal fun InputStream.readFullyInto(buffer: ByteArray, length: Int = buffer.size) {
    var offset = 0
    while (offset < length) {
        val read = read(buffer, offset, length - offset)
        if (read < 0) throw EOFException("Connection closed by the device")
        offset += read
    }
}
