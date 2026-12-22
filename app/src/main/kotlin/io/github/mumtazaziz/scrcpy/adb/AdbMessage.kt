package io.github.mumtazaziz.scrcpy.adb

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One ADB packet: a 24-byte little-endian header followed by an optional payload. */
class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray = EMPTY) {

    fun encodeHeader(): ByteArray = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        .putInt(command)
        .putInt(arg0)
        .putInt(arg1)
        .putInt(payload.size)
        // Ignored since protocol version 0x01000001, but older daemons verify it
        .putInt(payload.sumOf { it.toInt() and 0xff })
        .putInt(command.inv())
        .array()

    companion object {
        const val HEADER_SIZE = 24

        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val STLS = 0x534c5453
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val CLSE = 0x45534c43

        const val AUTH_TOKEN = 1
        const val AUTH_SIGNATURE = 2
        const val AUTH_RSA_PUBLIC_KEY = 3

        const val PROTOCOL_VERSION = 0x01000001
        const val STLS_VERSION = 0x01000000
        const val MAX_PAYLOAD = 1024 * 1024

        private val EMPTY = ByteArray(0)

        fun read(transport: AdbTransport): AdbMessage {
            val raw = ByteArray(HEADER_SIZE)
            transport.readFully(raw)
            val header = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            val command = header.getInt()
            val arg0 = header.getInt()
            val arg1 = header.getInt()
            val length = header.getInt()
            header.getInt() // checksum: both TCP and USB already guarantee integrity
            if (header.getInt() != command.inv()) throw IOException("Not an ADB device (malformed message)")
            if (length !in 0..MAX_PAYLOAD) throw IOException("Invalid ADB payload length: $length")
            val payload = if (length == 0) EMPTY else ByteArray(length).also(transport::readFully)
            return AdbMessage(command, arg0, arg1, payload)
        }
    }
}
