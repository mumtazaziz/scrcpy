package io.github.mumtazaziz.scrcpy

import android.content.Context
import io.github.mumtazaziz.scrcpy.adb.AdbKey
import io.github.mumtazaziz.scrcpy.protocol.ServerOptions
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec
import java.io.File

/** Persistent preferences. */
class Settings(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** 0 for no limit. */
    var maxSize: Int by IntPreference("max_size", 1280)
    var bitRateMbps: Int by IntPreference("bit_rate_mbps", 8)

    /** 0 for no limit. */
    var maxFps: Int by IntPreference("max_fps", 0)
    /** Null to negotiate the best codec with the device. */
    var videoCodec: VideoCodec?
        get() = VideoCodec.entries.find { it.option == preferences.getString("video_codec", null) }
        set(value) = preferences.edit().putString("video_codec", value?.option).apply()
    var audio: Boolean by BooleanPreference("audio", true)
    var turnScreenOff: Boolean by BooleanPreference("turn_screen_off", false)

    /** Addresses of the last network devices, most recent first. */
    var recentDevices: List<String>
        get() = preferences.getString("recent", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()
        private set(value) = preferences.edit().putString("recent", value.joinToString("\n")).apply()

    fun addRecentDevice(address: String) {
        recentDevices = (listOf(address) + (recentDevices - address)).take(8)
    }

    fun removeRecentDevice(address: String) {
        recentDevices = recentDevices - address
    }

    fun serverOptions() = ServerOptions(
        videoBitRate = bitRateMbps * 1_000_000,
        maxSize = maxSize,
        maxFps = maxFps,
        audio = audio,
    )

    private inner class IntPreference(private val key: String, private val default: Int) {
        operator fun getValue(owner: Any?, property: Any?) = preferences.getInt(key, default)
        operator fun setValue(owner: Any?, property: Any?, value: Int) = preferences.edit().putInt(key, value).apply()
    }

    private inner class BooleanPreference(private val key: String, private val default: Boolean) {
        operator fun getValue(owner: Any?, property: Any?) = preferences.getBoolean(key, default)
        operator fun setValue(owner: Any?, property: Any?, value: Boolean) = preferences.edit().putBoolean(key, value).apply()
    }
}

/** The identity of this app for the controlled devices. Slow the first time, do not call from the UI thread. */
fun Context.loadAdbKey(): AdbKey = AdbKey.loadOrCreate(File(filesDir, "adbkey"))
