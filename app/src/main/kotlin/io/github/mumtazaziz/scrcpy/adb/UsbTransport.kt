package io.github.mumtazaziz.scrcpy.adb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import java.io.IOException
import java.nio.ByteBuffer

/** ADB over a USB cable, with this device acting as the USB host. */
class UsbTransport(manager: UsbManager, device: UsbDevice) : AdbTransport {
    private val connection: UsbDeviceConnection
    private val adbInterface = findAdbInterface(device) ?: throw IOException("USB debugging is not enabled on the device")
    private val endpointIn = findEndpoint(UsbConstants.USB_DIR_IN)
    private val endpointOut = findEndpoint(UsbConstants.USB_DIR_OUT)

    // Asynchronous reads, because a blocking bulkTransfer() could not be interrupted by close()
    private val request = UsbRequest()
    private val requestLock = Any()
    private val readBuffer = ByteBuffer.allocateDirect(MAX_TRANSFER)
    private var reading = false
    private var closed = false
    private val writeLock = Any()

    init {
        connection = manager.openDevice(device) ?: throw IOException("Could not open the USB device")
        if (!connection.claimInterface(adbInterface, true) || !request.initialize(connection, endpointIn)) {
            connection.close()
            throw IOException("Could not access the USB debugging interface")
        }
    }

    private fun findEndpoint(direction: Int): UsbEndpoint = (0 until adbInterface.endpointCount)
        .map(adbInterface::getEndpoint)
        .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == direction }
        ?: throw IOException("Invalid USB debugging interface")

    override fun readFully(buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            readBuffer.clear()
            readBuffer.limit(minOf(buffer.size - offset, MAX_TRANSFER))
            synchronized(requestLock) {
                if (closed || !queueRead()) throw IOException("USB connection closed")
                reading = true
            }
            val completed = connection.requestWait()
            val wasClosed = synchronized(requestLock) {
                reading = false
                closed
            }
            if (wasClosed) {
                release()
                throw IOException("USB connection closed")
            }
            if (completed !== request) throw IOException("USB read failed")
            readBuffer.flip()
            // May be 0 for a zero-length packet
            val read = readBuffer.remaining()
            readBuffer.get(buffer, offset, read)
            offset += read
        }
    }

    @Suppress("DEPRECATION")
    private fun queueRead(): Boolean =
        if (Build.VERSION.SDK_INT >= 26) request.queue(readBuffer) else request.queue(readBuffer, readBuffer.limit())

    override fun write(message: AdbMessage) = synchronized(writeLock) {
        if (synchronized(requestLock) { closed }) throw IOException("USB connection closed")
        // The device expects the header and the payload in separate transfers
        writeTransfer(message.encodeHeader())
        if (message.payload.isNotEmpty()) writeTransfer(message.payload)
    }

    private fun writeTransfer(data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val sent = connection.bulkTransfer(endpointOut, data, offset, minOf(data.size - offset, MAX_TRANSFER), WRITE_TIMEOUT_MS)
            if (sent <= 0) throw IOException("USB write failed")
            offset += sent
        }
        // A transfer ends with a short packet
        if (data.size % endpointOut.maxPacketSize == 0) {
            connection.bulkTransfer(endpointOut, data, 0, 0, WRITE_TIMEOUT_MS)
        }
    }

    override fun close() {
        val releaseNow = synchronized(requestLock) {
            if (closed) return
            closed = true
            if (reading) request.cancel()
            !reading
        }
        // The native connection must not be freed while in use, so let the reader do it when the cancellation completes
        if (releaseNow) release()
    }

    private fun release() = synchronized(writeLock) {
        request.close()
        connection.releaseInterface(adbInterface)
        connection.close()
    }

    companion object {
        private const val MAX_TRANSFER = 16 * 1024 // limit of the USB API before Android 9
        private const val WRITE_TIMEOUT_MS = 5_000

        fun findAdbInterface(device: UsbDevice): UsbInterface? = (0 until device.interfaceCount)
            .map(device::getInterface)
            .firstOrNull { it.interfaceClass == 0xff && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 0x01 }
    }
}
