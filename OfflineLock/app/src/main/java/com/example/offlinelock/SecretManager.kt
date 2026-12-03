package com.example.offlinelock

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.security.SecureRandom

object SecretManager {
    private const val PREFS_NAME = "OfflineLockPrefs"
    private const val KEY_SECRET = "shared_secret"
    const val BT_UUID_STR = "8ce255c0-200a-11e0-ac64-0800200c9a66"

    fun getOrCreateSecret(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SECRET, null) ?: generateNewSecret(context)
    }

    fun generateNewSecret(context: Context): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val hex = bytes.joinToString("") { "%02x".format(it) }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SECRET, hex)
            .apply()
        return hex
    }

    fun buildPairingQrBitmap(context: Context, size: Int = 600): Bitmap {
        val secret = getOrCreateSecret(context)
        val payload = """{"secret":"$secret","uuid":"$BT_UUID_STR"}"""
        val bitMatrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bitmap.setPixel(x, y, if (bitMatrix[x, y]) Color.BLACK else Color.WHITE)
            }
        }
        return bitmap
    }
}
