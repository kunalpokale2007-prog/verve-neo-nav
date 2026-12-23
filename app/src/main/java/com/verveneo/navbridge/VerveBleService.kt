package com.verveneo.navbridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service keeping the BLE link to VERVE NEO alive and safely pushing 0x83 HUD frames
 * only on meaningful turn changes (with cooldown protection to avoid flash wear).
 */
@SuppressLint("MissingPermission")
class VerveBleService : Service() {

    companion object {
        private const val CHANNEL_ID = "verve_neo_nav"
        private const val NOTIF_ID = 4201

        @Volatile var isConnected = false
        @Volatile var statusText = "Idle"
        @Volatile var lastPreview: Bitmap? = null
        @Volatile var lastTurn: NavState = NavState()
        @Volatile var prefs: HudPrefs = HudPrefs()
        @Volatile private var activeInstance: VerveBleService? = null

        var onStatusChanged: (() -> Unit)? = null

        fun onNewNavTurn(context: Context, state: NavState) {
            lastTurn = state
            activeInstance?.handleTurnUpdate(state)
        }
    }

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var maxWriteBytes = 240
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("verve-ble-worker").apply { start() }
    private val workerHandler = Handler(workerThread.looper)

    @Volatile private var ack83Latch: CountDownLatch? = null
    @Volatile private var ack86Latch: CountDownLatch? = null
    @Volatile private var lastAck86Seq: Int = 0
    @Volatile private var pendingUpload: NavState? = null
    private val uploading = AtomicBoolean(false)

    private var lastUploadTimeMs = 0L
    private var lastUploadedManeuver: ManeuverType? = null
    private var lastUploadedRoad: String = ""
    private var vibratedForRoad: String = ""

    private val keepaliveRunnable = object : Runnable {
        override fun run() {
            if (isConnected && !uploading.get()) {
                sendRaw(VerveProtocol.keepalive0x6D())
            }
            mainHandler.postDelayed(this, 15000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureChannel()
        try {
            val notif = buildNotif("Ready to connect VERVE NEO")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: SecurityException) {
            statusText = "Allow Bluetooth permission first"
        }
        mainHandler.postDelayed(keepaliveRunnable, 15000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "CONNECT" -> connectWatch()
            "DISCONNECT" -> disconnectWatch()
            "TEST_VIBRATE" -> sendRaw(VerveProtocol.findWatch0x0B())
            "TEST_HUD" -> enqueueUpload(lastTurn, force = true)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        activeInstance = null
        mainHandler.removeCallbacks(keepaliveRunnable)
        disconnectWatch()
        workerThread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateStatus(msg: String) {
        statusText = msg
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotif(msg))
        mainHandler.post { onStatusChanged?.invoke() }
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Verve Neo Nav", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotif(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("Verve Neo Nav")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    private fun connectWatch() {
        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter: BluetoothAdapter? = bm.adapter
        if (adapter == null || !adapter.isEnabled) {
            updateStatus("Turn on Bluetooth first")
            return
        }
        val device = try {
            adapter.getRemoteDevice(VerveProtocol.TARGET_MAC)
        } catch (_: IllegalArgumentException) {
            adapter.bondedDevices.firstOrNull { it.name == VerveProtocol.TARGET_DEVICE_NAME }
        }
        if (device == null) {
            updateStatus("VERVE NEO not found — pair once in Android Bluetooth")
            return
        }
        updateStatus("Connecting to VERVE NEO...")
        gatt?.close()
        gatt = device.connectGatt(this, false, gattCallback, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
    }

    private fun disconnectWatch() {
        isConnected = false
        writeChar = null
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        updateStatus("Disconnected")
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                updateStatus("Connected — requesting MTU...")
                g.requestMtu(247)
            } else {
                isConnected = false
                writeChar = null
                updateStatus("Watch disconnected")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            maxWriteBytes = if (status == BluetoothGatt.GATT_SUCCESS && mtu >= 243) 240 else 20
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(VerveProtocol.SERVICE_UUID)
            if (svc == null) {
                updateStatus("Service 0xF618 not found")
                return
            }
            val notify = svc.getCharacteristic(VerveProtocol.NOTIFY_CHAR_UUID)
            writeChar = svc.getCharacteristic(VerveProtocol.WRITE_CHAR_UUID)
            if (notify != null) {
                g.setCharacteristicNotification(notify, true)
                val cccd = notify.getDescriptor(VerveProtocol.CCCD_UUID)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(cccd)
                    }
                }
            }
            isConnected = writeChar != null
            updateStatus("Ready (${maxWriteBytes}B writes)")
            workerHandler.postDelayed({ sendRaw(VerveProtocol.timeSync0x68()) }, 500)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            handleRx(ch.value ?: return)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleRx(value)
        }
    }

    private fun handleRx(bytes: ByteArray) {
        if (bytes.size < 6) return
        val isFc = bytes[0] == 0x00.toByte() && bytes[1] == 0xFC.toByte()
        if (!isFc) return
        val seq = bytes[3].toInt() and 0xFF
        val type = bytes[4].toInt() and 0xFF
        val cmd = bytes[5].toInt() and 0xFF

        if (type == 0x04 && cmd == 0x83) {
            ack83Latch?.countDown()
        } else if (type == 0x01 && cmd == 0x86) {
            lastAck86Seq = seq
            ack86Latch?.countDown()
        } else if (type == 0x01 && cmd == 0x84) {
            sendRaw(VerveProtocol.ack(seq, 0x84))
        }
    }

    private fun sendRaw(bytes: ByteArray): Boolean {
        val g = gatt ?: return false
        val ch = writeChar ?: return false
        for (attempt in 0 until 8) {
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == 0
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                ch.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
            if (ok) return true
            try { Thread.sleep(5L) } catch (_: InterruptedException) { return false }
        }
        return false
    }

    private fun handleTurnUpdate(state: NavState) {
        if (!isConnected) return
        val p = prefs
        val turnKey = "${state.maneuver}:${state.roadName}"

        if (p.vibrateOnTurn && state.distanceMeters <= p.vibrateDistanceMeters && vibratedForRoad != turnKey) {
            vibratedForRoad = turnKey
            sendRaw(VerveProtocol.findWatch0x0B())
        }

        val changed = state.maneuver != lastUploadedManeuver || state.roadName != lastUploadedRoad
        val cooledDown = System.currentTimeMillis() - lastUploadTimeMs >= p.minCooldownMs
        if (changed && cooledDown) {
            enqueueUpload(state, force = false)
        }
    }

    private fun enqueueUpload(state: NavState, force: Boolean) {
        if (!isConnected) {
            updateStatus("Not connected to watch")
            return
        }
        if (uploading.get()) {
            pendingUpload = state
            return
        }
        if (!force && System.currentTimeMillis() - lastUploadTimeMs < prefs.minCooldownMs) {
            return
        }
        uploading.set(true)
        workerHandler.post { performUpload(state) }
    }

    private fun performUpload(state: NavState) {
        try {
            val started = System.currentTimeMillis()
            val bmp = HudRenderer.render(state, prefs)
            lastPreview = bmp
            val payload = VerveProtocol.encodeBitmapToRgb565Payload(bmp)
            val blocks = VerveProtocol.splitPayloadIntoBlocks(payload)

            updateStatus("Sending ${state.instruction} (${blocks.size} blocks)...")

            val latch86 = CountDownLatch(1)
            ack86Latch = latch86
            sendRaw(VerveProtocol.slotInfoQuery0x86())
            if (latch86.await(1500, TimeUnit.MILLISECONDS)) {
                sendRaw(VerveProtocol.ack(lastAck86Seq, 0x86))
                Thread.sleep(40)
            }

            for ((idx, pair) in blocks.withIndex()) {
                val (offset, data) = pair
                val writes = VerveProtocol.build0x83BlockWrites(data, offset, maxWriteBytes)
                val latch = CountDownLatch(1)
                ack83Latch = latch
                for (chunk in writes) {
                    sendRaw(chunk)
                    Thread.sleep(if (maxWriteBytes >= 240) 5L else 8L)
                }
                if (!latch.await(4500, TimeUnit.MILLISECONDS)) {
                    updateStatus("Timeout on block ${idx + 1}/${blocks.size}")
                    return
                }
            }

            sendRaw(VerveProtocol.faceSlotQuery0x84())
            lastUploadTimeMs = System.currentTimeMillis()
            lastUploadedManeuver = state.maneuver
            lastUploadedRoad = state.roadName
            val secs = String.format("%.1f", (lastUploadTimeMs - started) / 1000.0)
            updateStatus("Updated: ${state.instruction} (${secs}s)")
        } catch (e: Exception) {
            updateStatus("Upload error: ${e.message}")
        } finally {
            uploading.set(false)
            val next = pendingUpload
            pendingUpload = null
            if (next != null && isConnected) {
                enqueueUpload(next, force = false)
            }
        }
    }
}
