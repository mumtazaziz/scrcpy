package io.github.mumtazaziz.scrcpy.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/** Expected values are taken from the official serialization tests (app/tests/test_control_msg_serialize.c). */
class ControlMessageTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun key() = assertArrayEquals(
        bytes(0, 1, 0, 0, 0, 0x42, 0, 0, 0, 5, 0, 0, 0, 0x41),
        ControlMessage.key(ControlMessage.ACTION_UP, keycode = 66, repeat = 5, metaState = 0x41),
    )

    @Test
    fun touch() = assertArrayEquals(
        bytes(
            2, 0,
            0x12, 0x34, 0x56, 0x78, 0x87, 0x65, 0x43, 0x21,
            0, 0, 0, 0x64, 0, 0, 0, 0xc8, // 100, 200
            0x04, 0x38, 0x07, 0x80, // 1080, 1920
            0xff, 0xff, // full pressure
            0, 0, 0, 0, 0, 0, 0, 0,
        ),
        ControlMessage.touch(ControlMessage.ACTION_DOWN, 0x1234567887654321L, 100, 200, Size(1080, 1920), 1f),
    )

    @Test
    fun scroll() = assertArrayEquals(
        bytes(
            3,
            0, 0, 0x01, 0x04, 0, 0, 0x04, 0x02, // 260, 1026
            0x04, 0x38, 0x07, 0x80,
            0, 0, // 0
            0x80, 0, // -16, clamped
            0, 0, 0, 0,
        ),
        ControlMessage.scroll(260, 1026, Size(1080, 1920), 0f, -20f),
    )

    @Test
    fun simpleMessages() {
        assertArrayEquals(bytes(4, 1), ControlMessage.backOrScreenOn(ControlMessage.ACTION_UP))
        assertArrayEquals(bytes(10, 0), ControlMessage.displayPower(false))
        assertArrayEquals(bytes(17), ControlMessage.resetVideo())
    }
}
