package io.github.mumtazaziz.scrcpy.ui

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import io.github.mumtazaziz.scrcpy.MirrorSession
import io.github.mumtazaziz.scrcpy.R
import io.github.mumtazaziz.scrcpy.Settings
import io.github.mumtazaziz.scrcpy.adb.AdbTransport
import io.github.mumtazaziz.scrcpy.adb.HostPort
import io.github.mumtazaziz.scrcpy.adb.TcpTransport
import io.github.mumtazaziz.scrcpy.adb.UsbTransport
import io.github.mumtazaziz.scrcpy.loadAdbKey
import io.github.mumtazaziz.scrcpy.protocol.ControlMessage
import io.github.mumtazaziz.scrcpy.protocol.Size
import io.github.mumtazaziz.scrcpy.protocol.TouchTracker

/**
 * Displays and controls a device.
 *
 * The activity is never recreated on configuration changes (see `configChanges` in the manifest): only the layout is
 * adapted, so the session continues without interruption.
 */
class MirrorActivity : Activity(), SurfaceHolder.Callback {
    private lateinit var root: LinearLayout
    private lateinit var surfaceView: AspectRatioSurfaceView
    private lateinit var navigationBar: LinearLayout
    private lateinit var statusPanel: View
    private lateinit var statusProgress: View
    private lateinit var statusText: TextView
    private lateinit var statusButtons: View

    private var session: MirrorSession? = null
    private val touchTracker = TouchTracker { session?.send(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        volumeControlStream = AudioManager.STREAM_MUSIC
        setContentView(R.layout.activity_mirror)
        root = findViewById(R.id.root)
        surfaceView = findViewById(R.id.surface)
        navigationBar = findViewById(R.id.navigation_bar)
        statusPanel = findViewById(R.id.status_panel)
        statusProgress = findViewById(R.id.status_progress)
        statusText = findViewById(R.id.status_text)
        statusButtons = findViewById(R.id.status_buttons)

        findViewById<View>(R.id.status_close).setOnClickListener { finish() }
        findViewById<View>(R.id.status_retry).setOnClickListener { connect() }
        findViewById<View>(R.id.button_close).setOnClickListener { finish() }
        findViewById<View>(R.id.button_back).setOnClickListener { pressBack() }
        findViewById<View>(R.id.button_home).setOnClickListener { pressKey(KeyEvent.KEYCODE_HOME) }
        findViewById<View>(R.id.button_recents).setOnClickListener { pressKey(KeyEvent.KEYCODE_APP_SWITCH) }
        findViewById<View>(R.id.button_power).setOnClickListener { pressKey(KeyEvent.KEYCODE_POWER) }

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::handleBack)
        }
        updateRotationAnimation()
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }

        setupInput()
        surfaceView.holder.addCallback(this)
        updateOrientation(resources.configuration)
        connect()
    }

    // --- Session ---

    private fun connect() {
        val open = transportFactory() ?: return finish()
        session?.close()
        showStatus(getString(R.string.status_connecting), inProgress = true)
        val settings = Settings(this)
        val context = applicationContext
        val listener = SessionListener()
        val session = MirrorSession(
            openTransport = open,
            loadKey = { context.loadAdbKey() },
            loadServer = { context.assets.open("scrcpy-server").use { it.readBytes() } },
            options = settings.serverOptions(),
            videoCodec = settings.videoCodec,
            turnScreenOff = settings.turnScreenOff,
            listener = listener,
        )
        listener.session = session
        this.session = session
        surfaceView.holder.surface?.takeIf { it.isValid }?.let(session::setSurface)
        session.start()
    }

    private fun transportFactory(): (() -> AdbTransport)? {
        @Suppress("DEPRECATION")
        val usbDevice = intent.getParcelableExtra<UsbDevice>(EXTRA_USB_DEVICE)
        if (usbDevice != null) {
            val manager = getSystemService(UsbManager::class.java)
            return { UsbTransport(manager, usbDevice) }
        }
        val address = intent.getStringExtra(EXTRA_ADDRESS)?.let(HostPort::parse) ?: return null
        return { TcpTransport(address) }
    }

    /** Forwards the events to the UI thread, unless another session has been started in the meantime. */
    private inner class SessionListener : MirrorSession.Listener {
        lateinit var session: MirrorSession

        private fun post(block: () -> Unit) = runOnUiThread {
            if (this@MirrorActivity.session === session && !isDestroyed) block()
        }

        override fun onAuthorizationRequired() =
            post { showStatus(getString(R.string.status_authorize), inProgress = true) }

        override fun onConnected(deviceName: String) = post {
            title = deviceName
            intent.getStringExtra(EXTRA_ADDRESS)?.let(Settings(this@MirrorActivity)::addRecentDevice)
        }

        override fun onVideoSizeChanged(size: Size) = post {
            hideStatus()
            surfaceView.videoSize = size
            touchTracker.setVideoSize(size)
            // Follow the orientation of the device. The activity handles this change itself, it is not restarted.
            requestedOrientation = when {
                size.width > size.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                size.width < size.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }

        override fun onAudioUnavailable() =
            post { Toast.makeText(this@MirrorActivity, R.string.audio_unavailable, Toast.LENGTH_LONG).show() }

        override fun onEnded(error: Exception?) = post {
            touchTracker.cancel()
            val reason = error?.let { it.message ?: it.javaClass.simpleName }
            showStatus(
                if (reason == null) getString(R.string.status_disconnected) else getString(R.string.status_failed, reason),
                inProgress = false,
            )
        }
    }

    private fun showStatus(text: String, inProgress: Boolean) {
        statusText.text = text
        statusProgress.visibility = if (inProgress) View.VISIBLE else View.GONE
        statusButtons.visibility = if (inProgress) View.GONE else View.VISIBLE
        statusPanel.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusPanel.visibility = View.GONE
    }

    override fun onStop() {
        super.onStop()
        touchTracker.cancel()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    // --- Surface ---

    override fun surfaceCreated(holder: SurfaceHolder) {
        session?.setSurface(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        session?.setSurface(null)
    }

    // --- Window ---

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateOrientation(newConfig)
        updateRotationAnimation()
    }

    /** Put the navigation bar on the shortest side, to leave as much space as possible to the video. */
    private fun updateOrientation(configuration: Configuration) {
        val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        root.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        navigationBar.orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val thickness = resources.getDimensionPixelSize(R.dimen.navigation_bar_thickness)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        navigationBar.layoutParams =
            if (landscape) LinearLayout.LayoutParams(thickness, match) else LinearLayout.LayoutParams(match, thickness)
        val container = findViewById<View>(R.id.video_container)
        container.layoutParams =
            if (landscape) LinearLayout.LayoutParams(0, match, 1f) else LinearLayout.LayoutParams(match, 0, 1f)
        for (i in 0 until navigationBar.childCount) {
            navigationBar.getChildAt(i).layoutParams =
                if (landscape) LinearLayout.LayoutParams(match, 0, 1f) else LinearLayout.LayoutParams(0, match, 1f)
        }
    }

    /**
     * Avoid the transition of the system on rotation, like camera apps.
     *
     * A seamless rotation does not even freeze the screen, but the system only accepts it if its own navigation bar stays
     * in place, i.e. with gesture navigation. Otherwise it would use a cross-fade, so prefer to switch at once.
     */
    private fun updateRotationAnimation() {
        val attributes = window.attributes
        val animation = if (Build.VERSION.SDK_INT >= 30 && !hasNavigationButtons()) {
            WindowManager.LayoutParams.ROTATION_ANIMATION_SEAMLESS
        } else {
            WindowManager.LayoutParams.ROTATION_ANIMATION_JUMPCUT
        }
        if (attributes.rotationAnimation == animation) return
        attributes.rotationAnimation = animation
        window.attributes = attributes
    }

    /** Whether the navigation bar of this device contains buttons (even if it is hidden), unlike the gesture handle. */
    @TargetApi(30)
    private fun hasNavigationButtons(): Boolean {
        val insets = windowManager.currentWindowMetrics.windowInsets
            .getInsetsIgnoringVisibility(WindowInsets.Type.tappableElement())
        return insets.left > 0 || insets.right > 0 || insets.bottom > 0 // the top is the status bar
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateRotationAnimation() // the navigation mode may have been changed in the settings
        if (hasFocus) hideSystemBars() else touchTracker.cancel()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.apply {
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    // --- Input ---

    @SuppressLint("ClickableViewAccessibility") // raw touches are forwarded, there is nothing to click locally
    private fun setupInput() {
        surfaceView.setOnTouchListener { view, event ->
            forwardTouch(view, event)
            true
        }
        surfaceView.setOnGenericMotionListener { view, event -> forwardScroll(view, event) }
    }

    private fun forwardTouch(view: View, event: MotionEvent) {
        if (view.width == 0 || view.height == 0) return
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        // The index is only relevant for *_DOWN and *_UP: a move contains the positions of all the pointers
        val index = event.actionIndex
        val id = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> touchTracker.down(
                id, event.getX(index) / width, event.getY(index) / height, event.getPressure(index),
                isFirst = event.actionMasked == MotionEvent.ACTION_DOWN,
            )
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                touchTracker.move(event.getPointerId(i), event.getX(i) / width, event.getY(i) / height, event.getPressure(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
                touchTracker.up(id, event.getX(index) / width, event.getY(index) / height)
            MotionEvent.ACTION_CANCEL -> touchTracker.cancel()
        }
    }

    private fun forwardScroll(view: View, event: MotionEvent): Boolean {
        val size = surfaceView.videoSize ?: return false
        if (event.actionMasked != MotionEvent.ACTION_SCROLL || !event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return false
        val message = ControlMessage.scroll(
            (event.x * size.width / view.width).toInt().coerceIn(0, size.width - 1),
            (event.y * size.height / view.height).toInt().coerceIn(0, size.height - 1),
            size,
            event.getAxisValue(MotionEvent.AXIS_HSCROLL),
            event.getAxisValue(MotionEvent.AXIS_VSCROLL),
        )
        session?.send(message)
        return true
    }

    /** Forward physical keyboards, except the keys handled by this device. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val forward = statusPanel.visibility != View.VISIBLE &&
            event.action != @Suppress("DEPRECATION") KeyEvent.ACTION_MULTIPLE &&
            event.keyCode != KeyEvent.KEYCODE_BACK &&
            event.keyCode != KeyEvent.KEYCODE_UNKNOWN &&
            event.keyCode !in VOLUME_KEYS
        if (!forward) return super.dispatchKeyEvent(event)
        session?.send(ControlMessage.key(event.action, event.keyCode, event.repeatCount, event.metaState))
        return true
    }

    private fun handleBack() {
        // Until connected (or once disconnected), leave
        if (statusPanel.visibility == View.VISIBLE) finish() else pressBack()
    }

    @SuppressLint("GestureBackNavigation") // only for Android 12 and lower, see onCreate()
    @Deprecated("Replaced by OnBackInvokedDispatcher since Android 13")
    override fun onBackPressed() = handleBack()

    private fun pressBack() {
        session?.send(ControlMessage.backOrScreenOn(KeyEvent.ACTION_DOWN))
        session?.send(ControlMessage.backOrScreenOn(KeyEvent.ACTION_UP))
    }

    private fun pressKey(keycode: Int) {
        session?.send(ControlMessage.key(KeyEvent.ACTION_DOWN, keycode))
        session?.send(ControlMessage.key(KeyEvent.ACTION_UP, keycode))
    }

    companion object {
        private const val EXTRA_ADDRESS = "address"
        private const val EXTRA_USB_DEVICE = "usb_device"

        private val VOLUME_KEYS = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)

        fun intent(context: Context, address: HostPort): Intent =
            Intent(context, MirrorActivity::class.java).putExtra(EXTRA_ADDRESS, address.toString())

        fun intent(context: Context, device: UsbDevice): Intent =
            Intent(context, MirrorActivity::class.java).putExtra(EXTRA_USB_DEVICE, device)
    }
}
