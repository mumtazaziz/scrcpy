package io.github.mumtazaziz.scrcpy.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.mumtazaziz.scrcpy.R
import io.github.mumtazaziz.scrcpy.Settings
import io.github.mumtazaziz.scrcpy.adb.AdbPairing
import io.github.mumtazaziz.scrcpy.adb.HostPort
import io.github.mumtazaziz.scrcpy.adb.UsbTransport
import io.github.mumtazaziz.scrcpy.adb.WrongPairingCodeException
import io.github.mumtazaziz.scrcpy.loadAdbKey
import io.github.mumtazaziz.scrcpy.protocol.VideoCodec
import kotlin.concurrent.thread

/** Selects the device to control. */
class MainActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var usbManager: UsbManager
    private lateinit var addressField: EditText

    /** What to do once the local network permission is granted. */
    private var pendingAction: (() -> Unit)? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshUsbDevices()
            if (intent.action == ACTION_USB_PERMISSION) {
                @Suppress("DEPRECATION")
                val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                if (usbManager.hasPermission(device)) startActivity(MirrorActivity.intent(context, device))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        usbManager = getSystemService(USB_SERVICE) as UsbManager
        setContentView(R.layout.activity_main)

        addressField = findViewById(R.id.address)
        if (savedInstanceState == null) addressField.setText(settings.recentDevices.firstOrNull())
        addressField.setOnEditorActionListener { _, action, _ ->
            // IME_NULL for the Enter key of a physical keyboard
            (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_NULL).also { if (it) connect(addressField.text.toString()) }
        }
        findViewById<View>(R.id.connect).setOnClickListener { connect(addressField.text.toString()) }
        findViewById<View>(R.id.pair).setOnClickListener { withLocalNetworkPermission(::showPairingDialog) }
        setupOptions()

        val filter = IntentFilter(ACTION_USB_PERMISSION).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            // A forged broadcast would be harmless: the permission is always checked
            @SuppressLint("UnspecifiedRegisterReceiverFlag")
            registerReceiver(usbReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshRecentDevices()
        refreshUsbDevices()
    }

    override fun onDestroy() {
        unregisterReceiver(usbReceiver)
        super.onDestroy()
    }

    // --- Network ---

    private fun connect(text: String) {
        val address = HostPort.parse(text)
        if (address == null) {
            addressField.error = getString(R.string.invalid_address)
            return
        }
        withLocalNetworkPermission { startActivity(MirrorActivity.intent(this, address)) }
    }

    private fun refreshRecentDevices() {
        val recent = settings.recentDevices
        findViewById<View>(R.id.recent_title).visibility = if (recent.isEmpty()) View.GONE else View.VISIBLE
        val container = findViewById<ViewGroup>(R.id.recent_devices)
        container.removeAllViews()
        for (address in recent) {
            val item = addItem(container, address)
            item.setOnClickListener {
                addressField.setText(address)
                connect(address)
            }
            item.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setMessage(getString(R.string.remove_device, address))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.remove) { _, _ ->
                        settings.removeRecentDevice(address)
                        refreshRecentDevices()
                    }
                    .show()
                true
            }
        }
    }

    private fun addItem(container: ViewGroup, text: String): TextView {
        val item = layoutInflater.inflate(R.layout.item_device, container, false) as TextView
        item.text = text
        container.addView(item)
        return item
    }

    private fun showPairingDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_pair, null)
        val address = view.findViewById<EditText>(R.id.pair_address)
        val code = view.findViewById<EditText>(R.id.pair_code)
        val status = view.findViewById<TextView>(R.id.pair_status)
        // The port differs from the connection one, but the host is the same
        HostPort.parse(addressField.text.toString())?.let {
            address.setText(it.copy(port = 1).toString().removeSuffix("1"))
            address.setSelection(address.length())
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pair_title)
            .setView(view)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.pair, null)
            .show()
        val button: Button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        button.setOnClickListener {
            val target = HostPort.parse(address.text.toString(), defaultPort = null)
            if (target == null) {
                address.error = getString(R.string.invalid_pairing_address)
                return@setOnClickListener
            }
            val pairingCode = code.text.toString().trim()
            if (pairingCode.isEmpty()) {
                code.error = getString(R.string.pairing_code_required)
                return@setOnClickListener
            }
            button.isEnabled = false
            status.setText(R.string.pairing)
            status.visibility = View.VISIBLE
            val context = applicationContext
            thread(name = "pairing") {
                val error = try {
                    AdbPairing.pair(target, pairingCode, context.loadAdbKey())
                    null
                } catch (e: Exception) {
                    e
                }
                runOnUiThread {
                    if (isDestroyed || !dialog.isShowing) return@runOnUiThread
                    if (error == null) {
                        dialog.dismiss()
                        Toast.makeText(this, R.string.pairing_succeeded, Toast.LENGTH_LONG).show()
                    } else {
                        button.isEnabled = true
                        status.text = if (error is WrongPairingCodeException) {
                            getString(R.string.wrong_pairing_code)
                        } else {
                            getString(R.string.pairing_failed, error.message ?: error.javaClass.simpleName)
                        }
                    }
                }
            }
        }
    }

    /** Since Android 17, connecting to a device on the local network requires a runtime permission. */
    private fun withLocalNetworkPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT < 37 ||
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
        ) {
            action()
        } else {
            pendingAction = action
            requestPermissions(arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK), REQUEST_LOCAL_NETWORK)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_LOCAL_NETWORK) return
        val action = pendingAction
        pendingAction = null
        if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, R.string.local_network_required, Toast.LENGTH_LONG).show()
        }
        // Even if denied: the target may be reachable without it, for example through a VPN or on the Internet
        action?.invoke()
    }

    // --- USB ---

    private fun refreshUsbDevices() {
        val devices = usbManager.deviceList.values.filter { UsbTransport.findAdbInterface(it) != null }
        findViewById<View>(R.id.usb_title).visibility = if (devices.isEmpty()) View.GONE else View.VISIBLE
        val container = findViewById<ViewGroup>(R.id.usb_devices)
        container.removeAllViews()
        for (device in devices) {
            val name = listOfNotNull(device.manufacturerName, device.productName).joinToString(" ").ifBlank { device.deviceName }
            addItem(container, name).setOnClickListener { connectUsb(device) }
        }
    }

    private fun connectUsb(device: UsbDevice) {
        if (usbManager.hasPermission(device)) {
            startActivity(MirrorActivity.intent(this, device))
            return
        }
        // Mutable, because the system adds the result
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(packageName)
        usbManager.requestPermission(device, PendingIntent.getBroadcast(this, 0, intent, flags))
    }

    // --- Options ---

    private fun setupOptions() {
        val unlimited = getString(R.string.unlimited)
        setupSpinner(
            R.id.max_size, listOf(0, 1920, 1600, 1280, 1024, 800), settings.maxSize,
            { if (it == 0) unlimited else getString(R.string.pixels, it) },
        ) { settings.maxSize = it }
        setupSpinner(
            R.id.bit_rate, listOf(1, 2, 4, 8, 16, 32), settings.bitRateMbps,
            { getString(R.string.mbps, it) },
        ) { settings.bitRateMbps = it }
        setupSpinner(
            R.id.max_fps, listOf(0, 120, 90, 60, 30, 15), settings.maxFps,
            { if (it == 0) unlimited else getString(R.string.fps, it) },
        ) { settings.maxFps = it }
        setupSpinner(
            R.id.video_codec, listOf(null) + VideoCodec.entries, settings.videoCodec,
            { it?.name ?: getString(R.string.automatic) },
        ) { settings.videoCodec = it }

        findViewById<Switch>(R.id.audio).apply {
            isChecked = settings.audio
            setOnCheckedChangeListener { _, checked -> settings.audio = checked }
        }
        findViewById<Switch>(R.id.turn_screen_off).apply {
            isChecked = settings.turnScreenOff
            setOnCheckedChangeListener { _, checked -> settings.turnScreenOff = checked }
        }
    }

    private fun <T> setupSpinner(id: Int, values: List<T>, current: T, label: (T) -> String, onSelected: (T) -> Unit) {
        val spinner = findViewById<Spinner>(id)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, values.map(label)).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinner.setSelection(values.indexOf(current).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onSelected(values[position])
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private companion object {
        const val ACTION_USB_PERMISSION = "io.github.mumtazaziz.scrcpy.USB_PERMISSION"
        const val REQUEST_LOCAL_NETWORK = 1
    }
}
