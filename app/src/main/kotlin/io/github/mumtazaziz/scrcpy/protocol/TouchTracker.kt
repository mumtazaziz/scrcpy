package io.github.mumtazaziz.scrcpy.protocol

import kotlin.math.roundToInt

/**
 * Converts local touches to messages for the server, guaranteeing that no pointer remains stuck on the device.
 *
 * Constraints imposed by the server:
 *  - each message describes a single pointer, and the server itself computes `ACTION_POINTER_*` and the pointer indexes;
 *  - it only forgets a pointer on `ACTION_UP`: `ACTION_CANCEL` is injected as is, but the pointers remain registered;
 *  - it silently ignores events which do not match the current video size, for example during a rotation.
 *
 * Therefore, to cancel a gesture, send one `ACTION_CANCEL`, so that the app on the device does not handle it as a click,
 * then one `ACTION_UP` per pointer to clean up the server state (the device ignores them, no gesture is in progress).
 *
 * Coordinates are normalized to [0, 1], and clamped, since a finger may leave the view while still being tracked.
 *
 * Not thread-safe.
 */
class TouchTracker(private val send: (ByteArray) -> Unit) {
    private class Pointer(var x: Int, var y: Int)

    private val pointers = LinkedHashMap<Int, Pointer>()

    // Pointers released since the last size change: the server may have ignored the events if it changed the size earlier
    private val released = LinkedHashMap<Int, Pointer>()

    private var size: Size? = null

    /** To be called on every video size change. A gesture in progress is canceled, because its coordinates are obsolete. */
    fun setVideoSize(newSize: Size) {
        val oldSize = size
        if (oldSize == newSize) return
        size = newSize
        if (oldSize == null) return
        val all = released + pointers
        for (pointer in all.values) {
            pointer.x = pointer.x.coerceAtMost(newSize.width - 1)
            pointer.y = pointer.y.coerceAtMost(newSize.height - 1)
        }
        release(all)
        pointers.clear()
        released.clear()
    }

    /** A pointer went down. [isFirst] if there must not be any other pointer, i.e. on `ACTION_DOWN`. */
    fun down(id: Int, x: Float, y: Float, pressure: Float, isFirst: Boolean) {
        val size = size ?: return
        if (isFirst || id in pointers) cancel() // the end of the previous gesture was not received
        val pointer = Pointer(scale(x, size.width), scale(y, size.height))
        pointers[id] = pointer
        send(ControlMessage.ACTION_DOWN, id, pointer, size, pressure)
    }

    fun move(id: Int, x: Float, y: Float, pressure: Float) {
        val size = size ?: return
        // Unknown if the gesture has been canceled: ignore it until the next down
        val pointer = pointers[id] ?: return
        val newX = scale(x, size.width)
        val newY = scale(y, size.height)
        if (newX == pointer.x && newY == pointer.y) return // it is another pointer which moved
        pointer.x = newX
        pointer.y = newY
        send(ControlMessage.ACTION_MOVE, id, pointer, size, pressure)
    }

    fun up(id: Int, x: Float, y: Float) {
        val size = size ?: return
        val pointer = pointers.remove(id) ?: return
        pointer.x = scale(x, size.width)
        pointer.y = scale(y, size.height)
        send(ControlMessage.ACTION_UP, id, pointer, size, 0f)
        released[id] = pointer
    }

    /** Abort the gesture in progress, if any. */
    fun cancel() {
        release(pointers)
        released.putAll(pointers)
        pointers.clear()
    }

    private fun release(pointers: Map<Int, Pointer>) {
        val size = size ?: return
        val (firstId, firstPointer) = pointers.entries.firstOrNull() ?: return
        send(ControlMessage.ACTION_CANCEL, firstId, firstPointer, size, 0f)
        for ((id, pointer) in pointers) {
            send(ControlMessage.ACTION_UP, id, pointer, size, 0f)
        }
    }

    private fun send(action: Int, id: Int, pointer: Pointer, size: Size, pressure: Float) {
        send(ControlMessage.touch(action, id.toLong(), pointer.x, pointer.y, size, pressure))
    }

    private fun scale(position: Float, length: Int) = (position * length).roundToInt().coerceIn(0, length - 1)
}
