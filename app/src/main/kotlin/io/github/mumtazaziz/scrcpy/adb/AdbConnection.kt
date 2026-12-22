package io.github.mumtazaziz.scrcpy.adb

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AdbAuthException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** An authenticated connection to an adb daemon, multiplexing any number of [AdbStream]s. */
class AdbConnection private constructor(private val transport: AdbTransport) : Closeable {
    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private val nextLocalId = AtomicInteger(1)
    private val writeLock = Any()

    @Volatile
    private var closed = false

    /** The largest payload accepted by the device. */
    internal var maxPayload = 4096
        private set

    private fun handshake(key: AdbKey, onAuthorizationRequired: () -> Unit) {
        // The (empty) list of features is NUL-terminated for old daemons
        val banner = "host::\u0000".toByteArray()
        transport.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
        send(AdbMessage(AdbMessage.CNXN, AdbMessage.PROTOCOL_VERSION, AdbMessage.MAX_PAYLOAD, banner))
        var signatureSent = false
        var publicKeySent = false
        var tls = false
        while (true) {
            val message = try {
                AdbMessage.read(transport)
            } catch (e: IOException) {
                // With TLS 1.3, a rejected client certificate is only reported on the first read
                if (tls) throw AdbAuthException("The device rejected the connection, it must be paired first", e)
                if (publicKeySent) throw AdbAuthException("The connection was not authorized on the device", e)
                throw e
            }
            when (message.command) {
                AdbMessage.STLS -> {
                    if (tls) throw IOException("Unexpected TLS request")
                    send(AdbMessage(AdbMessage.STLS, AdbMessage.STLS_VERSION, 0))
                    transport.startTls(key)
                    tls = true
                }
                AdbMessage.AUTH -> {
                    if (message.arg0 != AdbMessage.AUTH_TOKEN) throw IOException("Unexpected authentication request")
                    if (!signatureSent) {
                        send(AdbMessage(AdbMessage.AUTH, AdbMessage.AUTH_SIGNATURE, 0, key.signToken(message.payload)))
                        signatureSent = true
                    } else if (!publicKeySent) {
                        // Unknown key: send it, and wait for the user to accept it on the device
                        val payload = (key.publicKeyLine() + "\u0000").toByteArray()
                        transport.setReadTimeout(AUTHORIZATION_TIMEOUT_MS)
                        send(AdbMessage(AdbMessage.AUTH, AdbMessage.AUTH_RSA_PUBLIC_KEY, 0, payload))
                        publicKeySent = true
                        onAuthorizationRequired()
                    } else {
                        throw AdbAuthException("The connection was not authorized on the device")
                    }
                }
                AdbMessage.CNXN -> {
                    maxPayload = message.arg1.coerceIn(1, AdbMessage.MAX_PAYLOAD)
                    transport.setReadTimeout(0)
                    return
                }
                else -> throw IOException("Unexpected message during the connection")
            }
        }
    }

    /** Open a stream to a service, for example `shell:ls` or `localabstract:name`. Fails if the device refuses it. */
    fun open(service: String): AdbStream {
        val stream = AdbStream(this, nextLocalId.getAndIncrement())
        streams[stream.localId] = stream
        try {
            if (closed) throw IOException("Connection closed")
            send(AdbMessage(AdbMessage.OPEN, stream.localId, 0, (service + "\u0000").toByteArray()))
            if (!stream.awaitOpen()) throw IOException("The device refused to open $service")
            return stream
        } catch (e: Exception) {
            streams.remove(stream.localId)
            throw e
        }
    }

    internal fun send(message: AdbMessage) {
        synchronized(writeLock) { transport.write(message) }
    }

    internal fun release(stream: AdbStream) {
        streams.remove(stream.localId)
    }

    private fun readLoop() {
        try {
            while (true) {
                val message = AdbMessage.read(transport)
                // For messages from the device, arg1 is our stream id
                val stream = streams[message.arg1]
                when (message.command) {
                    AdbMessage.OKAY -> stream?.onReady(message.arg0)
                    AdbMessage.WRTE -> stream?.onData(message.payload)
                    AdbMessage.CLSE -> {
                        streams.remove(message.arg1)
                        stream?.onRemoteClosed()
                    }
                    // We never request a reverse tunnel, so the device has no reason to open streams
                    AdbMessage.OPEN -> send(AdbMessage(AdbMessage.CLSE, 0, message.arg0))
                }
            }
        } catch (_: IOException) {
            // Closed locally, or connection lost
        } finally {
            close()
        }
    }

    override fun close() {
        closed = true
        transport.close()
        // All readers and writers are unblocked
        streams.values.forEach { it.onRemoteClosed() }
        streams.clear()
    }

    companion object {
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        private const val AUTHORIZATION_TIMEOUT_MS = 60_000

        /**
         * Authenticate over [transport], which is owned by the resulting connection (and closed on failure).
         *
         * [onAuthorizationRequired] is called if the user must accept the connection on the device.
         */
        fun connect(transport: AdbTransport, key: AdbKey, onAuthorizationRequired: () -> Unit = {}): AdbConnection {
            val connection = AdbConnection(transport)
            try {
                connection.handshake(key, onAuthorizationRequired)
            } catch (e: Exception) {
                transport.close()
                throw e
            }
            thread(name = "adb-reader", isDaemon = true) { connection.readLoop() }
            return connection
        }
    }
}
