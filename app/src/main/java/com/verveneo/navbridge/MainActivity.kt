package com.verveneo.navbridge

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var previewImage: ImageView
    private var pendingConnect = false

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val btOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            results[Manifest.permission.BLUETOOTH_CONNECT] == true
        if (btOk && pendingConnect) {
            pendingConnect = false
            sendAction("CONNECT")
        } else if (!btOk) {
            statusView.text = "Please allow Nearby devices / Bluetooth permission"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }

        val title = TextView(this).apply {
            text = "Verve Neo Nav Bridge"
            textSize = 22f
            setPadding(0, 0, 0, 12)
        }
        statusView = TextView(this).apply {
            text = VerveBleService.statusText
            textSize = 14f
            setPadding(0, 0, 0, 32)
        }
        previewImage = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            layoutParams = LinearLayout.LayoutParams(480, 560).apply {
                bottomMargin = 32
            }
            setImageBitmap(HudRenderer.render(VerveBleService.lastTurn, VerveBleService.prefs))
        }

        val connectBtn = Button(this).apply {
            text = "Connect VERVE NEO"
            setOnClickListener {
                if (hasBlePermission()) {
                    sendAction("CONNECT")
                } else {
                    pendingConnect = true
                    requestBlePermissions()
                }
            }
        }
        val notifBtn = Button(this).apply {
            text = "Enable Google Maps Notification Access"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        val vibBtn = Button(this).apply {
            text = "Test Watch Vibrate (0x0B)"
            setOnClickListener { sendAction("TEST_VIBRATE") }
        }
        val testHudBtn = Button(this).apply {
            text = "Push Test HUD Now (0x83)"
            setOnClickListener { sendAction("TEST_HUD") }
        }
        val discBtn = Button(this).apply {
            text = "Disconnect"
            setOnClickListener { sendAction("DISCONNECT") }
        }

        val vibSwitch = Switch(this).apply {
            text = "Vibrate on upcoming turn (0x0B)"
            isChecked = VerveBleService.prefs.vibrateOnTurn
            setPadding(0, 24, 0, 16)
            setOnCheckedChangeListener { _, checked ->
                VerveBleService.prefs = VerveBleService.prefs.copy(vibrateOnTurn = checked)
            }
        }

        val hint = TextView(this).apply {
            text = "Keep Google Maps navigating in the foreground or background. HUD uploads only on turn changes (with cooldown) to protect watch flash memory."
            textSize = 12f
            setPadding(0, 24, 0, 0)
        }

        root.addView(title)
        root.addView(statusView)
        root.addView(previewImage)
        root.addView(connectBtn)
        root.addView(notifBtn)
        root.addView(vibBtn)
        root.addView(testHudBtn)
        root.addView(vibSwitch)
        root.addView(discBtn)
        root.addView(hint)

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)

        VerveBleService.onStatusChanged = {
            statusView.text = VerveBleService.statusText
            VerveBleService.lastPreview?.let { previewImage.setImageBitmap(it) }
        }
        if (!hasBlePermission()) {
            requestBlePermissions()
        }
    }

    private fun hasBlePermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestBlePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (perms.isNotEmpty()) {
            permLauncher.launch(perms.toTypedArray())
        }
    }

    private fun sendAction(action: String) {
        if (!hasBlePermission()) {
            pendingConnect = action == "CONNECT"
            requestBlePermissions()
            return
        }
        val intent = Intent(this, VerveBleService::class.java).apply { this.action = action }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
