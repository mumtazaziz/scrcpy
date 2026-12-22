package io.github.mumtazaziz.scrcpy.adb

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A stream multiplexed over an [AdbConnection]. Each side may only have one unacknowledged write in flight. */
class AdbStream internal constructor(private val connection: AdbConnection, internal val localId: Int) : Closeable {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    private var remoteId = 0
    private var canWrite = false
    private var remoteClosed = false
    private var closed = false

    private val chunks = ArrayDeque<ByteArray>()
    private var chunkOffset = 0
    private var available = 0
    private var acknowledgePending = false

    internal fun awaitOpen(): Boolean = lock.withLock {
        while (remoteId == 0 && !remoteClosed) changed.await()
        remoteId != 0
    }

    internal fun onReady(remoteId: Int) = lock.withLock {
        this.remoteId = remoteId
        canWrite = true
        changed.signalAll()
    }

    internal fun onData(data: ByteArray) {
        val acknowledge = lock.withLock {
            if (closed) return
            chunks.addLast(data)
            available += data.size
            changed.signalAll()
            // Acknowledge immediately to not add a round trip per message, unless the consumer is late
            acknowledgePending = available > MAX_BUFFERED
            !acknowledgePending
        }
        if (acknowledge) acknowledge()
    }

    internal fun onRemoteClosed() = lock.withLock {
        remoteClosed = true
        changed.signalAll()
    }

    private fun acknowledge() = connection.send(AdbMessage(AdbMessage.OKAY, localId, remoteId))

    val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            var count = 0
            val acknowledge = lock.withLock {
                while (available == 0 && !remoteClosed && !closed) changed.await()
                if (closed || available == 0) return -1
                while (count < length && available > 0) {
                    val chunk = chunks.first()
                    val n = minOf(length - count, chunk.size - chunkOffset)
                    chunk.copyInto(buffer, offset + count, chunkOffset, chunkOffset + n)
                    count += n
                    available -= n
                    chunkOffset += n
                    if (chunkOffset == chunk.size) {
                        chunks.removeFirst()
                        chunkOffset = 0
                    }
                }
                (acknowledgePending && available <= MAX_BUFFERED && !remoteClosed).also { if (it) acknowledgePending = false }
            }
            if (acknowledge) acknowledge()
            return count
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            var start = offset
            val end = offset + length
            while (start < end) {
                val chunkEnd = minOf(end, start + connection.maxPayload)
                lock.withLock {
                    while (!canWrite && !remoteClosed && !closed) changed.await()
                    if (remoteClosed || closed) throw IOException("Stream closed")
                    canWrite = false
                }
                connection.send(AdbMessage(AdbMessage.WRTE, localId, remoteId, buffer.copyOfRange(start, chunkEnd)))
                start = chunkEnd
            }
        }
    }

    override fun close() {
        val notify = lock.withLock {
            if (closed) return
            closed = true
            chunks.clear()
            available = 0
            changed.signalAll()
            !remoteClosed
        }
        connection.release(this)
        if (notify) {
            try {
                connection.send(AdbMessage(AdbMessage.CLSE, localId, remoteId))
            } catch (_: IOException) {
                // The connection is already dead
            }
        }
    }

    private companion object {
        // Low, because buffering video means latency if the decoder is too slow; the device then drops frames instead
        const val MAX_BUFFERED = 256 * 1024
    }
}
