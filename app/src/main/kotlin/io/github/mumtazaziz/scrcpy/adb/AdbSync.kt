package io.github.mumtazaziz.scrcpy.adb

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Write [data] to a file on the device, the equivalent of `adb push`. */
fun AdbConnection.push(data: ByteArray, remotePath: String, mode: Int = 0b110_100_100) {
    open("sync:").use { stream ->
        fun send(id: String, value: Int, payload: ByteArray = ByteArray(0)) {
            val message = ByteBuffer.allocate(8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            stream.output.write(message.put(id.toByteArray()).putInt(value).put(payload).array())
        }

        val regularFile = 0x8000 // S_IFREG
        val target = "$remotePath,${regularFile or mode}".toByteArray()
        send("SEND", target.size, target)
        for (start in data.indices step SYNC_DATA_MAX) {
            val chunk = data.copyOfRange(start, minOf(data.size, start + SYNC_DATA_MAX))
            send("DATA", chunk.size, chunk)
        }
        send("DONE", (System.currentTimeMillis() / 1000).toInt())

        val header = ByteArray(8)
        stream.input.readFullyInto(header)
        val status = String(header, 0, 4)
        if (status != "OKAY") {
            val length = ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt()
            val reason = ByteArray(length.coerceIn(0, 4096))
            if (status == "FAIL") stream.input.readFullyInto(reason)
            throw IOException("Could not write $remotePath on the device: ${String(reason)}")
        }
        send("QUIT", 0)
    }
}

private const val SYNC_DATA_MAX = 64 * 1024
