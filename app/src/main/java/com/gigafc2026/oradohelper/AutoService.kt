package com.gigafc2026.oradohelper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Layanan inti: mengetuk layar, mengetik teks, dan menjalankan skenario
 * di dalam aplikasi ORADO (id.co.orado) maupun aplikasi lain di perangkat ini.
 */
class AutoService : AccessibilityService() {

    companion object {
        private const val TAG = "OradoAuto"

        @Volatile
        var instance: AutoService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, AutoService::class.java)
            val value = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return value.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == expected }
        }

        fun openAccessibilitySettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "layanan aksesibilitas aktif")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    fun screenSize(): Point {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val dm = resources.displayMetrics
            Point(dm.widthPixels, dm.heightPixels)
        }
    }

    /** Koordinat disimpan sebagai pecahan 0..1 agar tidak bergantung resolusi. */
    fun tap(fx: Double, fy: Double, durationMs: Long = 60L): Boolean {
        val size = screenSize()
        val x = (fx.coerceIn(0.0, 1.0) * size.x).toFloat()
        val y = (fy.coerceIn(0.0, 1.0) * size.y).toFloat()
        val path = Path().apply { moveTo(x, y) }
        return dispatch(path, durationMs)
    }

    fun swipe(fx: Double, fy: Double, fx2: Double, fy2: Double, durationMs: Long = 300L): Boolean {
        val size = screenSize()
        val path = Path().apply {
            moveTo((fx.coerceIn(0.0, 1.0) * size.x).toFloat(), (fy.coerceIn(0.0, 1.0) * size.y).toFloat())
            lineTo((fx2.coerceIn(0.0, 1.0) * size.x).toFloat(), (fy2.coerceIn(0.0, 1.0) * size.y).toFloat())
        }
        return dispatch(path, durationMs)
    }

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(30L)))
            .build()
        val latch = CountDownLatch(1)
        var completed = false
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    completed = true
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            mainHandler
        )
        latch.await(3, TimeUnit.SECONDS)
        return accepted && completed
    }

    /**
     * Menulis teks ke kolom yang sedang fokus. ACTION_SET_TEXT adalah jalur utama;
     * bila aplikasi menolaknya, teks ditempel lewat papan klip (ACTION_PASTE).
     */
    fun typeText(text: String): Boolean {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true

        return runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("orado", text))
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }

    fun pressEnter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return runCatching {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }.getOrDefault(false)
    }

    fun launchApp(packageName: String): Boolean = runCatching {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        true
    }.getOrDefault(false)

    fun back(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun home(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    private fun interpolate(value: String, account: Account): String = value
        .replace("{{username}}", account.username)
        .replace("{{password}}", account.password)
        .replace("{{label}}", account.label)

    /** Menjalankan daftar langkah secara berurutan (dipanggil dari thread latar). */
    fun runFlow(
        account: Account,
        steps: List<Step>,
        targetPackage: String,
        tapDelayMs: Long,
        log: (String) -> Unit
    ) {
        for ((index, step) in steps.withIndex()) {
            log("  ${index + 1}. ${step.describe()}")
            try {
                when (step.type) {
                    "tap" -> {
                        if (!tap(step.x ?: 0.5, step.y ?: 0.5)) log("     klik gagal dikirim")
                    }

                    "swipe" -> swipe(
                        step.x ?: 0.5, step.y ?: 0.8,
                        step.x2 ?: 0.5, step.y2 ?: 0.2
                    )

                    "type" -> {
                        val text = interpolate(step.text ?: "", account)
                        if (!typeText(text)) log("     tidak ada kolom teks yang fokus")
                    }

                    "key" -> if (!pressEnter()) log("     tombol tidak terkirim (butuh Android 11+ atau tombol di layar)")

                    "wait" -> Thread.sleep(step.ms ?: 1000L)

                    "launch" -> if (!launchApp(targetPackage)) log("     aplikasi $targetPackage tidak ditemukan")

                    "back" -> back()
                    "home" -> home()
                    "waitStable" -> Thread.sleep(1200L)
                    else -> log("     tipe langkah tidak dikenal: ${step.type}")
                }
            } catch (err: Exception) {
                log("     error: ${err.message}")
            }

            step.afterMs?.let { Thread.sleep(it) }
            if (step.type != "wait") Thread.sleep(tapDelayMs)
        }
    }
}
