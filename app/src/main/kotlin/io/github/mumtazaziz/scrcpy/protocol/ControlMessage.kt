package io.github.mumtazaziz.scrcpy.protocol

import java.nio.ByteBuffer

data class Size(val width: Int, val height: Int)

/** Serialization of the messages sent to the server. The format must match `ControlMessageReader` on the server side. */
object ControlMessage {
    const val ACTION_DOWN = 0
    const val ACTION_UP = 1
    const val ACTION_MOVE = 2
    const val ACTION_CANCEL = 3

    private const val TYPE_INJECT_KEYCODE: Byte = 0
    private const val TYPE_INJECT_TOUCH_EVENT: Byte = 2
    private const val TYPE_INJECT_SCROLL_EVENT: Byte = 3
    private const val TYPE_BACK_OR_SCREEN_ON: Byte = 4
    private const val TYPE_SET_DISPLAY_POWER: Byte = 10
    private const val TYPE_RESET_VIDEO: Byte = 17

    /** [action] is ACTION_DOWN or ACTION_UP, [keycode] and [metaState] are the Android constants. */
    fun key(action: Int, keycode: Int, repeat: Int = 0, metaState: Int = 0): ByteArray = ByteBuffer.allocate(14)
        .put(TYPE_INJECT_KEYCODE)
        .put(action.toByte())
        .putInt(keycode)
        .putInt(repeat)
        .putInt(metaState)
        .array()

    /** [videoSize] is the size [x] and [y] relate to; the server ignores the event if it is not the current one. */
    fun touch(action: Int, pointerId: Long, x: Int, y: Int, videoSize: Size, pressure: Float): ByteArray =
        ByteBuffer.allocate(32)
            .put(TYPE_INJECT_TOUCH_EVENT)
            .put(action.toByte())
            .putLong(pointerId)
            .putPosition(x, y, videoSize)
            .putShort((pressure.coerceIn(0f, 1f) * 0x10000).toInt().coerceAtMost(0xffff).toShort())
            .putInt(0) // action button (mouse only)
            .putInt(0) // buttons (mouse only)
            .array()

    fun scroll(x: Int, y: Int, videoSize: Size, horizontal: Float, vertical: Float): ByteArray = ByteBuffer.allocate(21)
        .put(TYPE_INJECT_SCROLL_EVENT)
        .putPosition(x, y, videoSize)
        .putShort(scrollToFixedPoint(horizontal))
        .putShort(scrollToFixedPoint(vertical))
        .putInt(0) // buttons
        .array()

    /** Press back, or turn the screen on if it is off. */
    fun backOrScreenOn(action: Int): ByteArray = byteArrayOf(TYPE_BACK_OR_SCREEN_ON, action.toByte())

    /** Turn the physical display on or off, while still mirroring. */
    fun displayPower(on: Boolean): ByteArray = byteArrayOf(TYPE_SET_DISPLAY_POWER, if (on) 1 else 0)

    /** Request the video stream to restart, beginning with a new config packet and a key frame. */
    fun resetVideo(): ByteArray = byteArrayOf(TYPE_RESET_VIDEO)

    private fun ByteBuffer.putPosition(x: Int, y: Int, size: Size) =
        putInt(x).putInt(y).putShort(size.width.toShort()).putShort(size.height.toShort())

    /** The range [-16, 16] is encoded as a signed 16-bit fixed-point value. */
    private fun scrollToFixedPoint(value: Float): Short =
        (value.coerceIn(-16f, 16f) / 16 * 0x8000).toInt().coerceAtMost(0x7fff).toShort()
}
