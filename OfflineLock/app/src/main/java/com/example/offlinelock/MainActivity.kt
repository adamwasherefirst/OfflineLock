package com.example.offlinelock

import android.Manifest
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat


class MainActivity : AppCompatActivity() {

    private lateinit var qrImage: ImageView
    private lateinit var statusText: TextView
    private lateinit var startBtn: Button
    private lateinit var stopListenerBtn: Button
    private lateinit var deactivateAdminBtn: Button

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshStatusUI()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Scan QR Code with Windows App to Pair"
            textSize = 18f
            gravity = Gravity.CENTER
        }

        qrImage = ImageView(this).apply {
            setImageBitmap(SecretManager.buildPairingQrBitmap(this@MainActivity))
            setPadding(0, 32, 0, 24)
        }

        statusText = TextView(this).apply {
            text = "Status: Checking..."
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }

        startBtn = Button(this).apply {
            text = "Activate Admin & Start Listener"
        }

        stopListenerBtn = Button(this).apply {
            text = "Stop Listener Only (Keep Admin)"
        }

        deactivateAdminBtn = Button(this).apply {
            text = "Stop Listener & Deactivate Admin"
        }

        val rotateKeyBtn = Button(this).apply {
            text = "Regenerate Secret Key"
        }

        layout.addView(title)
        layout.addView(qrImage)
        layout.addView(statusText)
        layout.addView(startBtn)
        layout.addView(stopListenerBtn)
        layout.addView(deactivateAdminBtn)
        layout.addView(rotateKeyBtn)
        setContentView(layout)

        requestRequiredPermissions()

        startBtn.setOnClickListener {
            val admin = ComponentName(this, LockDeviceAdminReceiver::class.java)
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (!dpm.isAdminActive(admin)) {
                val intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                    putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                    putExtra(
                        DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Allows locking your phone offline from your Windows PC."
                    )
                }
                startActivity(intent)
            } else {
                startLockListenerService()
            }
        }

        stopListenerBtn.setOnClickListener {
            stopService(Intent(this, LockListenerService::class.java))
            window.decorView.postDelayed({
                refreshStatusUI()
                Toast.makeText(this, "Listener paused (Device Admin kept active)", Toast.LENGTH_SHORT).show()
            }, 250)
        }

        deactivateAdminBtn.setOnClickListener {
            stopService(Intent(this, LockListenerService::class.java))
            val admin = ComponentName(this, LockDeviceAdminReceiver::class.java)
            val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            if (dpm.isAdminActive(admin)) {
                dpm.removeActiveAdmin(admin)
            }
            window.decorView.postDelayed({
                refreshStatusUI()
                Toast.makeText(this, "Listener stopped & Device Admin deactivated", Toast.LENGTH_SHORT).show()
            }, 300)
        }

        rotateKeyBtn.setOnClickListener {
            SecretManager.generateNewSecret(this)
            qrImage.setImageBitmap(SecretManager.buildPairingQrBitmap(this))
            Toast.makeText(this, "New secret generated. Re-scan QR on Windows.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(LockListenerService.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(
            this,
            stateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        unregisterReceiver(stateReceiver)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshStatusUI()
    }

    private fun refreshStatusUI() {
        val admin = ComponentName(this, LockDeviceAdminReceiver::class.java)
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val isAdmin = dpm.isAdminActive(admin)
        val isRunning = isServiceRunning(LockListenerService::class.java)

        statusText.text = when {
            isAdmin && isRunning -> "Status: Admin Active & Listener Running"
            isAdmin && !isRunning -> "Status: Admin Active (Listener Paused)"
            !isAdmin && isRunning -> "Status: Listener Running (Admin Inactive)"
            else -> "Status: Inactive"
        }

        startBtn.text = if (isAdmin) "Start Listener" else "Activate Admin & Start Listener"
        startBtn.isEnabled = !isRunning || !isAdmin
        stopListenerBtn.isEnabled = isRunning
        deactivateAdminBtn.isEnabled = isAdmin || isRunning
    }

    private fun startLockListenerService() {
        val serviceIntent = Intent(this, LockListenerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        window.decorView.postDelayed({ refreshStatusUI() }, 250)
        Toast.makeText(this, "Offline Lock Listener Started", Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION")
    private fun isServiceRunning(serviceClass: Class<*>): Boolean {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.getRunningServices(Int.MAX_VALUE)
            .any { it.service.className == serviceClass.name }
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
        }
    }
}
