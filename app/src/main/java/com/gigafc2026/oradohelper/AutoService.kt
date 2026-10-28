package com.gigafc2026.oradohelper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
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

        /** Kata pada tombol konfirmasi keypad keyguard (berbeda antar OEM). */
        private val CONFIRM_WORDS =
            listOf("enter", "centang", "ok", "done", "masuk", "confirm", "selesai")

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

    // ------------------------------------------------------- buka kunci PIN

    /**
     * Mengetik PIN kunci layar dengan menekan keypad milik SystemUI (eksperimental).
     *
     * Android tidak punya API resmi untuk membuka kunci aman, jadi tombol digit
     * dicari di pohon aksesibilitas seluruh jendela lalu diklik. Bila tombol tidak
     * diekspos sama sekali, proses berhenti dan dilaporkan gagal — sengaja tidak
     * menebak koordinat buta agar PIN tidak salah ketik dan memicu penguncian
     * percobaan (30 detik / reset perangkat pada beberapa OEM).
     *
     * Wajib dipanggil dari thread latar.
     */
    fun enterKeyguardPin(pin: String): Boolean {
        val digits = pin.filter { it.isDigit() }
        if (digits.isEmpty()) return false
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return false
        if (!keyguard.isKeyguardLocked) return true

        for (digit in digits) {
            if (!pressKeypadDigit(digit)) {
                Log.w(TAG, "tombol keypad '$digit' tidak ditemukan pada kunci layar")
                return false
            }
            Thread.sleep(140L)
        }

        // Sebagian keyguard memakai tombol centang/enter, sebagian membuka otomatis.
        pressKeypadConfirm()

        repeat(16) {
            if (!keyguard.isKeyguardLocked) return true
            Thread.sleep(250L)
        }
        return !keyguard.isKeyguardLocked
    }

    private fun pressKeypadDigit(digit: Char): Boolean {
        val label = digit.toString()
        for (node in keypadNodes(label)) {
            if (clickNode(node)) return true
        }
        return false
    }

    private fun pressKeypadConfirm(): Boolean {
        for (node in keypadNodes(null)) {
            val text = listOfNotNull(node.text, node.contentDescription)
                .joinToString(" ")
                .lowercase()
            if (CONFIRM_WORDS.none { text.contains(it) }) continue
            if (clickNode(node)) return true
        }
        return false
    }

    /** Klik node; bila tidak klikabel, ketuk tepat di tengah kotaknya. */
    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable) {
            val clicked = runCatching {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }.getOrDefault(false)
            if (clicked) return true
        }
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty) return false
        return tapAt(bounds.exactCenterX(), bounds.exactCenterY())
    }

    /**
     * Node dengan label tertentu dari semua jendela, node milik SystemUI lebih dulu
     * supaya ketukan tidak mendarat di tombol bernomor milik aplikasi lain.
     */
    private fun keypadNodes(label: String?): List<AccessibilityNodeInfo> {
        val system = mutableListOf<AccessibilityNodeInfo>()
        val others = mutableListOf<AccessibilityNodeInfo>()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { windows }.getOrNull().orEmpty().forEach { window ->
            runCatching { window.root }.getOrNull()?.let { roots.add(it) }
        }
        rootInActiveWindow?.let { roots.add(it) }
        for (root in roots) collectNodes(root, label, system, others, 0)
        system.addAll(others)
        return system
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        label: String?,
        system: MutableList<AccessibilityNodeInfo>,
        others: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (depth > 40 || system.size >= 6) return
        val values = listOfNotNull(node.text, node.contentDescription)
            .map { it.toString().trim() }
            .filter { it.isNotEmpty() }
        val matches = if (label == null) {
            values.isNotEmpty()
        } else {
            values.any { value ->
                value == label || value.split(' ', '/', ',', '.').any { it == label }
            }
        }
        if (matches) {
            val pkg = node.packageName?.toString().orEmpty()
            if (pkg.contains("systemui", ignoreCase = true)) system.add(node) else others.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectNodes(child, label, system, others, depth + 1)
        }
    }

    private fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatch(path, 60L)
    }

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
