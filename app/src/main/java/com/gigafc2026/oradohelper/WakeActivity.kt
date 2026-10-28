package com.gigafc2026.oradohelper

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager

/**
 * Pembuka layar sebelum ORADO dijalankan.
 *
 * Saat layar mati atau perangkat terkunci, `startActivity` tetap berhasil tetapi
 * Android menahan jendela ORADO di belakang keyguard: tidak ada satu pun ketukan
 * aksesibilitas yang sampai ke ORADO, sehingga pendaftaran gagal tanpa pesan.
 *
 * Activity transparan ini:
 * 1. meminta layar menyala (`setTurnScreenOn`),
 * 2. menampilkan diri di atas keyguard (`setShowWhenLocked`),
 * 3. meminta keyguard ditutup (`requestDismissKeyguard`) — berhasil otomatis bila
 *    kunci layar hanya "Geser"/tanpa kunci; bila perangkat memakai PIN, layar
 *    masukan PIN muncul dan opsional (eksperimental) diisi otomatis lewat
 *    `AutoService.enterKeyguardPin` bila pengguna mengaktifkannya di Setelan,
 * 4. membuka paket target lalu menutup diri.
 *
 * Judul dokumen: hanya jendela aplikasi, tidak ada UI yang terlihat pengguna.
 */
class WakeActivity : Activity() {

    companion object {
        private const val TAG = "OradoAuto"
        private const val EXTRA_PACKAGE = "target_package"

        /** Jeda sebelum activity dilepas agar layar sempat stabil. */
        private const val HOLD_MS = 1_200L

        /** Jeda agar bantalan PIN keyguard sempat tampil sebelum digit diketik. */
        private const val PIN_DELAY_MS = 900L

        /** Batas waktu percobaan buka kunci PIN. */
        private const val PIN_TIMEOUT_MS = 8_000L

        fun launch(context: Context, targetPackage: String) {
            val intent = Intent(context, WakeActivity::class.java)
                .putExtra(EXTRA_PACKAGE, targetPackage)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            runCatching { context.startActivity(intent) }
                .onFailure { Log.e(TAG, "WakeActivity gagal dibuka: ${it.message}") }
        }
    }

    private var opened = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Jendela ini menutupi layar kunci. Bila masih bisa disentuh, setiap
        // ketukan/geseran aksesibilitas akan mendarat di sini dan keypad PIN di
        // belakangnya tidak pernah menerima apa pun — itulah sebab buka PIN gagal
        // walau layar sudah menyala. Buat jendela ini tembus sentuhan.
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        )

        val target = intent.getStringExtra(EXTRA_PACKAGE)
            .orEmpty()
            .ifEmpty { runCatching { Store.load(this).targetPackage }.getOrDefault("") }

        val config = runCatching { Store.load(this) }.getOrNull()
        val pin = if (config?.pinUnlockEnabled == true) config.lockPin.filter { it.isDigit() } else ""

        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard != null && keyguard.isKeyguardLocked) {
            Log.i(TAG, "keyguard terkunci (aman=${keyguard.isDeviceLocked}) pin=${pin.isNotEmpty()}")
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = openTarget(target)
                override fun onDismissError() = openTarget(target)
                override fun onDismissCancelled() = openTarget(target)
            })

            if (pin.isNotEmpty()) {
                // Bantalan PIN baru tampil setelah permintaan di atas; ketik sesudah jeda.
                Handler(Looper.getMainLooper()).postDelayed({ typePin(pin, target) }, PIN_DELAY_MS)
                Handler(Looper.getMainLooper())
                    .postDelayed({ openTarget(target) }, PIN_DELAY_MS + PIN_TIMEOUT_MS)
            } else {
                // Jaring pengaman: bila callback tidak pernah datang, tetap buka target.
                Handler(Looper.getMainLooper()).postDelayed({ openTarget(target) }, HOLD_MS)
            }
            return
        }

        openTarget(target)
    }

    /** Mengetik PIN di thread latar, lalu membuka target apa pun hasilnya. */
    private fun typePin(pin: String, target: String) {
        Thread({
            val result = runCatching {
                AutoService.instance?.enterKeyguardPin(pin)
            }.getOrNull()
            val unlocked = result?.unlocked == true
            val detail = result?.detail ?: "layanan aksesibilitas tidak aktif"
            Log.i(TAG, "buka kunci PIN: ${if (unlocked) "berhasil" else "gagal"} — $detail")
            saveResult("${if (unlocked) "berhasil" else "gagal"} — $detail")
            Handler(Looper.getMainLooper()).post { openTarget(target) }
        }, "orado-pin").start()
    }

    private fun saveResult(text: String) {
        runCatching {
            val fresh = Store.load(this)
            fresh.pinLastResult = text
            Store.save(this, fresh)
        }
    }

    private fun openTarget(target: String) {
        if (opened) return
        opened = true

        if (target.isEmpty()) {
            Log.e(TAG, "paket target kosong")
            finish()
            return
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(target)
        if (launchIntent == null) {
            Log.e(TAG, "paket $target tidak ditemukan")
            finish()
            return
        }

        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        runCatching { startActivity(launchIntent) }
            .onFailure { Log.e(TAG, "buka $target gagal: ${it.message}") }

        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            Log.w(TAG, "perangkat masih terkunci saat $target dibuka — ketukan mungkin tidak sampai")
        }
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, HOLD_MS)
    }
}
