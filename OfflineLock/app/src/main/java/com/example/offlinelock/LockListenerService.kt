package com.example.offlinelock

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

class LockListenerService : Service() {

    companion object {
        val BT_UUID: UUID = UUID.fromString(SecretManager.BT_UUID_STR)
        const val SERVICE_NAME = "OfflinePhoneLock"
        const val UDP_DISCOVERY_PORT = 45678
        const val CHANNEL_ID = "OfflineLockChannel"
        const val ACTION_STOP_SERVICE = "com.example.offlinelock.ACTION_STOP_SERVICE"
        const val ACTION_STATE_CHANGED = "com.example.offlinelock.ACTION_STATE_CHANGED"
    }

    @Volatile private var isRunning = true
    private var tcpServer: ServerSocket? = null
    private var btServer: BluetoothServerSocket? = null
    private var udpReplySocket: DatagramSocket? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundNotification()
        startWifiListenerWithUdpBeacon()
        startBluetoothListener()
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Offline Lock Listener", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        // Notification "Stop Listener" action button
        val stopIntent = Intent(this, LockListenerService::class.java).apply {
            action = ACTION_STOP_SERVICE
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Tap notification body to open MainActivity
        val openAppIntent = Intent(this, MainActivity::class.java)
        val openAppPendingIntent = PendingIntent.getActivity(
            this,
            1,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopAction = Notification.Action.Builder(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Stop Listener",
            stopPendingIntent
        ).build()

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Offline Lock Active")
            .setContentText("Listening over Wi-Fi, Hotspot & Bluetooth")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(openAppPendingIntent)
            .addAction(stopAction)
            .build()

        startForeground(1, notification)
    }

    private fun startWifiListenerWithUdpBeacon() {
        thread(start = true) {
            try {
                tcpServer = ServerSocket(0)
                val localPort = tcpServer!!.localPort

                // 1. Broadcast to every active subnet (Router Wi-Fi + Hotspot)
                thread(start = true) {
                    DatagramSocket().use { udpSocket ->
                        udpSocket.broadcast = true
                        val payload = "OFFLINE_LOCK_HERE:$localPort".toByteArray(Charsets.UTF_8)
                        while (isRunning) {
                            try {
                                val interfaces = NetworkInterface.getNetworkInterfaces()
                                while (interfaces.hasMoreElements()) {
                                    val netIf = interfaces.nextElement()
                                    if (!netIf.isUp || netIf.isLoopback) continue
                                    for (ifAddr in netIf.interfaceAddresses) {
                                        val bcast = ifAddr.broadcast ?: continue
                                        val packet = DatagramPacket(payload, payload.size, bcast, UDP_DISCOVERY_PORT)
                                        udpSocket.send(packet)
                                    }
                                }
                            } catch (_: Exception) {}
                            Thread.sleep(2000)
                        }
                    }
                }

                // 2. Reply directly to Windows Default Gateway UDP probes (Hotspot fallback)
                thread(start = true) {
                    try {
                        udpReplySocket = DatagramSocket(UDP_DISCOVERY_PORT)
                        val buf = ByteArray(128)
                        val replyBytes = "OFFLINE_LOCK_HERE:$localPort".toByteArray(Charsets.UTF_8)
                        while (isRunning) {
                            val req = DatagramPacket(buf, buf.size)
                            udpReplySocket?.receive(req)
                            val text = String(req.data, 0, req.length, Charsets.UTF_8).trim()
                            if (text == "DISCOVER_OFFLINE_LOCK") {
                                val resp = DatagramPacket(replyBytes, replyBytes.size, req.address, req.port)
                                udpReplySocket?.send(resp)
                            }
                        }
                    } catch (_: Exception) {}
                }

                while (isRunning) {
                    val client = tcpServer?.accept() ?: break
                    thread(start = true) {
                        client.use { socket ->
                            socket.soTimeout = 3000
                            handleAuthSession(socket.getInputStream(), socket.getOutputStream())
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBluetoothListener() {
        thread(start = true) {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            while (isRunning) {
                try {
                    val adapter = btManager.adapter
                    if (adapter == null || !adapter.isEnabled) {
                        Thread.sleep(3000)
                        continue
                    }
                    btServer = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, BT_UUID)
                    while (isRunning && adapter.isEnabled) {
                        val socket = btServer?.accept() ?: break
                        thread(start = true) {
                            socket.use { s ->
                                handleAuthSession(s.inputStream, s.outputStream)
                            }
                        }
                    }
                    btServer?.close()
                } catch (_: Exception) {
                    if (isRunning) Thread.sleep(3000)
                }
            }
        }
    }

    private fun handleAuthSession(input: InputStream, output: OutputStream) {
        try {
            val reader = BufferedReader(InputStreamReader(input))
            val writer = PrintWriter(OutputStreamWriter(output), true)

            val nonceBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val nonceHex = nonceBytes.joinToString("") { "%02x".format(it) }
            writer.println("CHALLENGE:$nonceHex")

            val response = reader.readLine()?.trim() ?: return
            if (!response.startsWith("LOCK:")) return
            val clientHmac = response.removePrefix("LOCK:")

            val sharedSecret = SecretManager.getOrCreateSecret(this)
            val expectedHmac = computeHmacSha256(sharedSecret, nonceHex)
            if (MessageDigest.isEqual(clientHmac.toByteArray(), expectedHmac.toByteArray())) {
                writer.println("LOCKED")
                lockPhoneNow()
            } else {
                writer.println("DENIED")
            }
        } catch (_: Exception) {}
    }

    private fun computeHmacSha256(secret: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun lockPhoneNow() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComponent = ComponentName(this, LockDeviceAdminReceiver::class.java)
        if (dpm.isAdminActive(adminComponent)) {
            dpm.lockNow()
        }
    }

    override fun onDestroy() {
        isRunning = false
        try {
            tcpServer?.close()
            btServer?.close()
            udpReplySocket?.close()
        } catch (_: Exception) {}
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
