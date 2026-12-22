package io.github.mumtazaziz.scrcpy.protocol

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class TouchTrackerTest {
    private val sent = mutableListOf<String>()
    private val tracker = TouchTracker { message ->
        val buffer = ByteBuffer.wrap(message)
        assertEquals(2, buffer.get().toInt())
        val action = listOf("down", "up", "move", "cancel")[buffer.get().toInt()]
        sent += "$action ${buffer.getLong()} ${buffer.getInt()},${buffer.getInt()} ${buffer.getShort()}x${buffer.getShort()}"
    }

    private fun assertSent(vararg expected: String) {
        assertEquals(expected.toList(), sent)
        sent.clear()
    }

    @Test
    fun eachPointerKeepsItsOwnIdAndPosition() {
        tracker.setVideoSize(Size(100, 200))
        tracker.down(0, 0.1f, 0.1f, 1f, isFirst = true)
        tracker.down(1, 0.5f, 0.5f, 1f, isFirst = false)
        assertSent("down 0 10,20 100x200", "down 1 50,100 100x200")

        // Only the pointers which actually moved are sent
        tracker.move(0, 0.1f, 0.1f, 1f)
        tracker.move(1, 0.6f, 0.5f, 1f)
        assertSent("move 1 60,100 100x200")

        // The first finger is lifted first
        tracker.up(0, 0.1f, 0.1f)
        tracker.move(1, 0.7f, 0.5f, 1f)
        tracker.down(0, 0.2f, 0.2f, 1f, isFirst = false)
        tracker.up(1, 0.7f, 0.5f)
        tracker.up(0, 0.2f, 0.2f)
        assertSent(
            "up 0 10,20 100x200",
            "move 1 70,100 100x200",
            "down 0 20,40 100x200",
            "up 1 70,100 100x200",
            "up 0 20,40 100x200",
        )
    }

    @Test
    fun cancelReleasesEveryPointer() {
        tracker.setVideoSize(Size(100, 200))
        tracker.down(0, 0.1f, 0.1f, 1f, isFirst = true)
        tracker.down(3, 0.5f, 0.5f, 1f, isFirst = false)
        sent.clear()

        tracker.cancel()
        // The cancel must come first, otherwise the device would handle a click
        assertSent("cancel 0 10,20 100x200", "up 0 10,20 100x200", "up 3 50,100 100x200")

        // The rest of the gesture is ignored
        tracker.move(0, 0.9f, 0.9f, 1f)
        tracker.up(0, 0.9f, 0.9f)
        tracker.cancel()
        assertSent()

        tracker.down(0, 0f, 0f, 1f, isFirst = true)
        assertSent("down 0 0,0 100x200")
    }

    @Test
    fun rotationCancelsWithTheNewSize() {
        tracker.setVideoSize(Size(100, 200))
        tracker.down(0, 0.5f, 0.9f, 1f, isFirst = true)
        tracker.setVideoSize(Size(100, 200)) // not a rotation
        sent.clear()

        // The server ignores events having another size than the current one
        tracker.setVideoSize(Size(200, 100))
        assertSent("cancel 0 50,99 200x100", "up 0 50,99 200x100")
        tracker.move(0, 0.1f, 0.1f, 1f)
        assertSent()
    }

    @Test
    fun rotationReleasesPointersLiftedJustBefore() {
        tracker.setVideoSize(Size(100, 200))
        tracker.down(0, 0.5f, 0.1f, 1f, isFirst = true)
        tracker.up(0, 0.5f, 0.1f) // ignored by the server if it already rotated
        sent.clear()
        tracker.setVideoSize(Size(200, 100))
        assertSent("cancel 0 50,20 200x100", "up 0 50,20 200x100")
        tracker.setVideoSize(Size(100, 200))
        assertSent()
    }

    @Test
    fun missedUpIsRecovered() {
        tracker.setVideoSize(Size(100, 200))
        tracker.down(0, 0.1f, 0.1f, 1f, isFirst = true)
        tracker.down(1, 0.2f, 0.1f, 1f, isFirst = false)
        sent.clear()
        tracker.down(0, 0.5f, 0.5f, 1f, isFirst = true)
        assertSent("cancel 0 10,20 100x200", "up 0 10,20 100x200", "up 1 20,20 100x200", "down 0 50,100 100x200")
    }

    @Test
    fun positionsOutsideTheVideoAreClamped() {
        tracker.down(0, 0.1f, 0.1f, 1f, isFirst = true) // no video yet
        assertSent()
        tracker.setVideoSize(Size(100, 200))
        tracker.down(0, 1f, 1f, 1f, isFirst = true)
        tracker.move(0, -0.5f, 1.5f, 1f)
        assertSent("down 0 99,199 100x200", "move 0 0,199 100x200")
    }
}
