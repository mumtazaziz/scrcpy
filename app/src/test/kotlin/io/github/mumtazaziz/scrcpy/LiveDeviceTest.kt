package io.github.mumtazaziz.scrcpy

import io.github.mumtazaziz.scrcpy.adb.AdbConnection
import io.github.mumtazaziz.scrcpy.adb.AdbKey
import io.github.mumtazaziz.scrcpy.adb.AdbPairing
import io.github.mumtazaziz.scrcpy.adb.HostPort
import io.github.mumtazaziz.scrcpy.adb.TcpTransport
import io.github.mumtazaziz.scrcpy.protocol.MediaStream
import io.github.mumtazaziz.scrcpy.protocol.ScrcpyServer
import io.github.mumtazaziz.scrcpy.protocol.ServerOptions
import io.github.mumtazaziz.scrcpy.protocol.Size
import io.github.mumtazaziz.scrcpy.protocol.TouchTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.io.File
import kotlin.concurrent.thread

/**
 * Tests against a real device, skipped unless these environment variables are defined:
 *  - `ADB_TEST_DEVICE`: address of the device (`host:port`)
 *  - `ADB_TEST_PAIRING`: `host:port,code` to test pairing
 *  - `ADB_TEST_OUTPUT`: directory where the key is kept and the raw streams are written
 */
class LiveDeviceTest {
    private val directory = File(System.getenv("ADB_TEST_OUTPUT") ?: System.getProperty("java.io.tmpdir")!!)
    private val key = AdbKey.loadOrCreate(File(directory, "adbkey"))

    private fun connect(): AdbConnection {
        val device = System.getenv("ADB_TEST_DEVICE")
        assumeNotNull(device)
        return AdbConnection.connect(TcpTransport(HostPort.parse(device)!!), key) { println("Authorization required") }
    }

    @Test
    fun pair() {
        val pairing = System.getenv("ADB_TEST_PAIRING")
        assumeNotNull(pairing)
        val (address, code) = pairing.split(',')
        AdbPairing.pair(HostPort.parse(address)!!, code, key)
    }

    @Test
    fun shell() = connect().use { adb ->
        assertEquals("hello", adb.open("shell:echo hello").use { it.input.bufferedReader().readText().trim() })
        // More than the flow control window
        val count = adb.open("exec:head -c 5000000 /dev/zero").use { stream ->
            Thread.sleep(500)
            stream.input.readBytes().size
        }
        assertEquals(5_000_000, count)
    }

    @Test
    fun mirror() = connect().use { adb ->
        val binary = File("src/main/assets/scrcpy-server").readBytes()
        val server = run {
            ScrcpyServer.install(adb, binary)
            println(ScrcpyServer.listVideoEncoders(adb))
            ScrcpyServer.start(adb, ServerOptions(maxSize = 640), ::println)
        }
        println("Device: ${server.deviceName}")
        server.use {
            val touch = TouchTracker(server::send)
            var videoPackets = 0
            var audioPackets = 0
            val audioFile = File(directory, "audio.txt").printWriter()
            val audio = thread {
                runCatching {
                    audioFile.println("codec=%08x".format(server.audio!!.readCodecId()))
                    while (true) {
                        server.audio.readPacket(object : MediaStream.Listener {
                            override fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean) {
                                audioPackets++
                                if (audioPackets < 5) audioFile.println("length=$length pts=$pts config=$isConfig ${data.take(minOf(length, 20))}")
                            }
                        })
                    }
                }
            }
            File(directory, "video.h264").outputStream().use { file ->
                assertEquals(0x68323634, server.video.readCodecId())
                val stop = thread {
                    Thread.sleep(3000)
                    // Two-finger gesture, then a canceled one
                    touch.down(0, 0.3f, 0.3f, 1f, true)
                    touch.down(1, 0.7f, 0.7f, 1f, false)
                    for (i in 1..5) {
                        touch.move(0, 0.3f - i * 0.02f, 0.3f, 1f)
                        touch.move(1, 0.7f + i * 0.02f, 0.7f, 1f)
                        Thread.sleep(50)
                    }
                    touch.up(0, 0.2f, 0.3f)
                    touch.up(1, 0.8f, 0.7f)
                    Thread.sleep(1000)
                    touch.down(0, 0.3f, 0.3f, 1f, true)
                    touch.down(1, 0.7f, 0.7f, 1f, false)
                    touch.cancel()
                    Thread.sleep(500)
                    touch.down(0, 0.5f, 0.5f, 1f, true)
                    touch.up(0, 0.5f, 0.5f)
                    Thread.sleep((System.getenv("ADB_TEST_SECONDS") ?: "5").toLong() * 1000)
                    server.close()
                }
                runCatching {
                    while (true) {
                        server.video.readPacket(object : MediaStream.Listener {
                            override fun onSession(size: Size) {
                                println("Session: $size")
                                touch.setVideoSize(size)
                            }

                            override fun onPacket(data: ByteArray, length: Int, pts: Long, isConfig: Boolean, isKeyFrame: Boolean) {
                                videoPackets++
                                file.write(data, 0, length)
                            }
                        })
                    }
                }
                stop.join()
            }
            audio.join()
            audioFile.close()
            println("$videoPackets video packets, $audioPackets audio packets")
            assertTrue(videoPackets >= 2)
        }
    }
}
