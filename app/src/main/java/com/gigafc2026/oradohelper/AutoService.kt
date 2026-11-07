package com.gigafc2026.oradohelper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Layanan inti: mengetuk layar, mengetik teks, dan menjalankan skenario
 * di dalam aplikasi ORADO (id.co.orado) maupun aplikasi lain di perangkat ini.
 */
class AutoService : AccessibilityService() {

    companion object {
        private const val TAG = "OradoAuto"

        /**
         * Paket lapisan sistem yang wajar tampil di tengah skenario (keyguard,
         * dialog izin, peluncur). Selain daftar ini dan paket target, layar
         * dianggap berpindah ke aplikasi lain.
         */
        private val SYSTEM_SURFACES =
            listOf("systemui", "keyguard", "lockscreen", "launcher", "permission", ".home")

        /** Jarak minimum antar tangkapan layar (batas sistem ±333 ms). */
        private const val SHOT_GAP_MS = 400L

        /** Kata pada tombol konfirmasi keypad keyguard (berbeda antar OEM). */
        private val CONFIRM_WORDS =
            listOf("enter", "centang", "ok", "done", "masuk", "confirm", "selesai")

        /**
         * Label tombol "tutup semua" di layar Recent Apps. Teksnya berbeda antar
         * OEM (AOSP: "Hapus semua" / "Clear all"; Samsung: "Tutup semua").
         */
        private val CLEAR_ALL_WORDS = listOf(
            "hapus semua", "tutup semua", "bersihkan semua", "kosongkan semua",
            "hapus semua aplikasi", "tutup semua aplikasi",
            "clear all", "close all", "remove all", "dismiss all", "end all"
        )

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

    /** Waktu tangkapan layar terakhir; dipakai untuk menjaga jarak antar tangkapan. */
    private var lastShotAt = 0L

    override fun onServiceConnected() {
        runCatching { startProximityWatch() }
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "layanan aksesibilitas aktif")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { stopProximityWatch() }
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

    /** Hasil penutupan aplikasi target; `detail` dicatat di kartu Riwayat. */
    data class CloseResult(val closed: Boolean, val detail: String)

    /**
     * Menutup aplikasi target setelah pendaftaran selesai.
     *
     * Cara utama: **Recent Apps → "Tutup semua"**. Tombol HOME saja tidak cukup —
     * aplikasi hanya di-minimize dan kartunya tetap menumpuk di Recent Apps,
     * persis seperti yang terlihat di perangkat. Setelah kartunya dibuang, sisa
     * proses yang masih di-cache dihentikan lewat `killBackgroundProcesses`.
     *
     * Keberhasilan tidak lagi disimpulkan dari "ORADO tidak lagi di depan": di One
     * UI tombol tutup semua kadang meleset, layar kembali ke HOME, dan hasilnya
     * dulu tetap dilaporkan "ditutup" padahal kartunya masih ada. Sekarang kartu
     * ORADO diperiksa langsung di Recent Apps sesudah penutupan, dan bila masih
     * ada kartunya digeser keluar satu per satu.
     */
    fun closeApp(packageName: String): CloseResult {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) {
            home()
            Thread.sleep(800L)
            runCatching { getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(packageName) }
            return CloseResult(false, "Recent Apps tidak bisa dibuka — ORADO hanya dipindah ke latar belakang")
        }
        Thread.sleep(900L)

        // 1) Tekan "Tutup semua" / "Hapus semua".
        var clearAll = clearAllNodes().firstOrNull()
        if (clearAll == null) {
            // Sebagian OEM menaruh tombol di ujung daftar kartu; geser sekali lalu cari lagi.
            swipe(0.5, 0.72, 0.5, 0.3, 260L)
            Thread.sleep(500L)
            clearAll = clearAllNodes().firstOrNull()
        }
        val pressedClearAll = clearAll != null && clickNode(clearAll)
        Thread.sleep(1_000L)

        // 2) Periksa langsung: kartu ORADO masih ada di daftar?
        var lingering = targetCardVisible(packageName)
        var how = if (pressedClearAll) "tombol tutup semua" else "tanpa tombol tutup semua"

        // 3) Bila masih ada, geser kartunya sendiri keluar dari daftar.
        if (lingering && dismissTargetCard(packageName)) {
            Thread.sleep(900L)
            lingering = targetCardVisible(packageName)
            how = "menggeser kartu ORADO keluar dari Recent Apps"
        }

        home()
        Thread.sleep(700L)
        val stillInFront = foregroundPackage() == packageName
        runCatching { getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(packageName) }
        return if (!lingering && !stillInFront) {
            CloseResult(true, "ORADO ditutup lewat Recent Apps ($how) — sudah tidak ada di daftar")
        } else {
            CloseResult(
                false,
                "ORADO BELUM tertutup: kartunya masih ada di Recent Apps setelah $how — " +
                    "tutup manual sekali agar perilakunya terlihat di riwayat"
            )
        }
    }

    /** Label tampilan aplikasi (mis. "Orado") untuk dicari di Recent Apps. */
    private fun appLabel(targetPackage: String): String = runCatching {
        val info = packageManager.getApplicationInfo(targetPackage, 0)
        packageManager.getApplicationLabel(info).toString()
    }.getOrDefault("").lowercase().trim()

    /** true bila kartu aplikasi target masih terlihat di layar Recent Apps. */
    private fun targetCardVisible(targetPackage: String): Boolean {
        val label = appLabel(targetPackage)
        return recentsRoots().any { containsTargetOrLabel(it, targetPackage, label, 0) }
    }

    /** Akar pohon tampilan di layar saat ini, tanpa jendela milik aplikasi ini. */
    private fun recentsRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { windows }.getOrNull().orEmpty().forEach { window ->
            val root = runCatching { window.root }.getOrNull() ?: return@forEach
            if (root.packageName?.toString() == packageName) return@forEach
            roots.add(root)
        }
        rootInActiveWindow?.let { if (it.packageName?.toString() != packageName) roots.add(it) }
        return roots
    }

    private fun containsTargetOrLabel(
        node: AccessibilityNodeInfo,
        targetPackage: String,
        label: String,
        depth: Int
    ): Boolean {
        if (depth > 40) return false
        if (node.packageName?.toString() == targetPackage) return true
        if (matchesLabel(node, label)) return true
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (containsTargetOrLabel(child, targetPackage, label, depth + 1)) return true
        }
        return false
    }

    private fun matchesLabel(node: AccessibilityNodeInfo, label: String): Boolean {
        if (label.isEmpty()) return false
        return listOfNotNull(node.text, node.contentDescription).any { raw ->
            val text = raw.toString().lowercase().trim()
            text == label || text.startsWith(label)
        }
    }

    /** Menggeser kartu ORADO keluar dari daftar Recent Apps. */
    private fun dismissTargetCard(targetPackage: String): Boolean {
        val label = appLabel(targetPackage)
        val size = screenSize()
        for (root in recentsRoots()) {
            val node = findTargetNode(root, targetPackage, label, 0) ?: continue
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            if (bounds.isEmpty) continue
            val fx = (bounds.exactCenterX() / size.x).toDouble()
            val fromY = (bounds.exactCenterY() / size.y).toDouble()
            val toY = (fromY - 0.22).coerceAtLeast(0.03)
            if (swipe(fx, fromY, fx, toY, 220L)) {
                Log.i(TAG, "kartu ORADO digeser keluar dari Recent Apps")
                return true
            }
        }
        return false
    }

    private fun findTargetNode(
        node: AccessibilityNodeInfo,
        targetPackage: String,
        label: String,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.packageName?.toString() == targetPackage || matchesLabel(node, label)) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findTargetNode(child, targetPackage, label, depth + 1)?.let { return it }
        }
        return null
    }

    /** Paket aplikasi yang sedang di depan (launcher bila sudah kembali ke home). */
    fun foregroundPackage(): String? = runCatching {
        rootInActiveWindow?.packageName?.toString()
    }.getOrNull()

    /**
     * Menunggu sampai jendela [targetPackage] benar-benar di depan.
     *
     * Jeda tetap 2 detik setelah membuka aplikasi membuat klik selalu terlambat
     * dari jadwal; dengan menunggu jendela siap, klik dikirim begitu aplikasi
     * tampil (biasanya jauh di bawah 1 detik).
     */
    fun waitForForeground(targetPackage: String, timeoutMs: Long): Boolean {
        var waited = 0L
        while (waited < timeoutMs) {
            if (foregroundPackage() == targetPackage) return true
            Thread.sleep(100L)
            waited += 100L
        }
        return foregroundPackage() == targetPackage
    }

    /**
     * Memastikan [targetPackage] benar-benar tampil di depan sebelum ada ketukan.
     *
     * `startActivity` bisa "berhasil" tanpa jendela target pernah muncul: saat
     * layar baru bangun, perangkat masih terkunci, atau pembukaan latar ditahan
     * sistem, layar tetap memperlihatkan aplikasi sebelumnya. Ketukan terekam
     * berbasis koordinat lalu mendarat di aplikasi itu, bukan di ORADO.
     *
     * Karena itu pembukaan diulang dari layanan aksesibilitas (yang tidak terkena
     * pembatasan pembukaan aktivitas latar) dan hasilnya diperiksa lewat paket
     * jendela aktif, bukan ditebak dengan jeda tetap.
     */
    fun openTargetApp(targetPackage: String, timeoutMs: Long): Boolean {
        if (targetPackage.isEmpty()) return false
        for (attempt in 1..3) {
            if (foregroundPackage() == targetPackage) return true
            if (attempt > 1) {
                // Layar yang menganggur tidak menerima sentuhan dan jendela target
                // tidak akan pernah tampil; nyalakan dulu sebelum mencoba lagi.
                runCatching { wakeScreenForUnlock() }
                Thread.sleep(350L)
            }
            launchApp(targetPackage)
            val wait = if (attempt == 3) timeoutMs else timeoutMs / 2
            if (waitForForeground(targetPackage, wait)) return true
        }
        return foregroundPackage() == targetPackage
    }

    // ------------------------------------------------- sensor kedekatan
    //
    // "Perlindungan dari sentuhan tidak sengaja": bila bagian atas layar tertutup
    // (saku, tas, ponsel tengkurap, layar terlipat), Android membuang SEMUA sentuhan
    // selama layar menyala — termasuk ketukan yang dikirim layanan aksesibilitas.
    // Gestur tetap dilaporkan "selesai" tanpa error, jadi pendaftaran tampak
    // berjalan padahal tidak ada tombol yang tertekan. Karena itu sensor ini
    // dipantau terus-menerus dan statusnya dipakai untuk menunggu, bukan sekadar
    // dicatat.

    private val proximityNear = java.util.concurrent.atomic.AtomicBoolean(false)
    private val proximityKnown = java.util.concurrent.atomic.AtomicBoolean(false)
    private var proximitySensor: Sensor? = null
    private var proximityListener: SensorEventListener? = null

    /** Mulai memantau sensor kedekatan; aman dipanggil berulang. */
    fun startProximityWatch() {
        if (proximityListener != null) return
        val manager = runCatching { getSystemService(SensorManager::class.java) }.getOrNull() ?: return
        val sensor = runCatching { manager.getDefaultSensor(Sensor.TYPE_PROXIMITY) }.getOrNull() ?: return
        val max = if (sensor.maximumRange > 0f) sensor.maximumRange else 1f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val value = event.values.firstOrNull() ?: return
                proximityNear.set(value < max * 0.7f)
                proximityKnown.set(true)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val registered = runCatching {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }.getOrDefault(false)
        if (!registered) return
        proximitySensor = sensor
        proximityListener = listener
        Log.i(TAG, "pemantauan sensor kedekatan aktif (jangkauan $max)")
    }

    fun stopProximityWatch() {
        val listener = proximityListener ?: return
        runCatching { getSystemService(SensorManager::class.java)?.unregisterListener(listener) }
        proximityListener = null
        proximitySensor = null
    }

    /**
     * true bila ada sesuatu yang menutupi bagian atas ponsel.
     *
     * Memakai nilai dari pemantauan berjalan; bila pemantauan belum aktif (mis.
     * sensor baru terdaftar) dilakukan satu pembacaan langsung. Bila perangkat
     * tidak punya sensor kedekatan, hasilnya false — jangan menghalangi apa pun.
     */
    fun proximityCovered(): Boolean {
        if (proximityKnown.get()) return proximityNear.get()
        val manager = runCatching { getSystemService(SensorManager::class.java) }.getOrNull() ?: return false
        val sensor = runCatching { getDefaultSensorSafe(manager) }.getOrNull() ?: return false
        val latch = CountDownLatch(1)
        var near = false
        val max = if (sensor.maximumRange > 0f) sensor.maximumRange else 1f
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val value = event.values.firstOrNull() ?: return
                near = value < max * 0.7f
                latch.countDown()
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        runCatching { manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL) }
        latch.await(400, TimeUnit.MILLISECONDS)
        runCatching { manager.unregisterListener(listener) }
        return near
    }

    private fun getDefaultSensorSafe(manager: SensorManager): Sensor? =
        runCatching { manager.getDefaultSensor(Sensor.TYPE_PROXIMITY) }.getOrNull()

    /**
     * Menunggu sampai bagian atas ponsel tidak tertutup lagi.
     *
     * Dipanggil sebelum layar dinyalakan (mencegah perlindungan aktif sejak awal)
     * dan sebelum ketukan dikirim. Bila sensor tetap tertutup sampai batas waktu,
     * hasilnya false: pemanggil mencatat peringatan lalu tetap melanjutkan, supaya
     * sensor yang kotor/rusak tidak membuat pendaftaran tidak pernah berjalan.
     *
     * @return true bila sensor bebas, tidak ada sensor, atau perangkat sudah bebas.
     */
    fun waitForProximityClear(maxMs: Long, log: ((String) -> Unit)? = null): Boolean {
        if (!proximityCovered()) return true
        startProximityWatch()
        log?.invoke("sensor di atas layar tertutup — menunggu ponsel tidak tertutup (maks $maxMs ms)")
        var waited = 0L
        while (waited < maxMs) {
            Thread.sleep(250L)
            waited += 250L
            if (!proximityCovered()) {
                log?.invoke("sensor di atas layar bebas setelah $waited ms")
                return true
            }
        }
        return !proximityCovered()
    }

    // ------------------------------------------------- tangkapan layar

    /**
     * Menyimpan tangkapan layar ke penyimpanan privat aplikasi, lalu
     * mengembalikan path relatifnya (mis. `shots/20260101-195500/10-langkah-01-tap.jpg`).
     *
     * Membutuhkan `android:canTakeScreenshot="true"` dan Android 11+; bila tidak
     * tersedia hanya null yang dikembalikan dan eksekusi tetap berjalan.
     */
    fun captureScreen(sessionId: String, label: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.i(TAG, "tangkapan layar butuh Android 11+ — dilewati")
            return null
        }
        // Google membatasi frekuensi pengambilan; beri jarak antar tangkapan.
        val gap = System.currentTimeMillis() - lastShotAt
        if (gap in 1 until SHOT_GAP_MS) Thread.sleep(SHOT_GAP_MS - gap)

        val raw = captureBitmap() ?: return null
        lastShotAt = System.currentTimeMillis()
        return runCatching {
            val width = 720
            val height = (raw.height * (width.toFloat() / raw.width)).toInt().coerceAtLeast(1)
            val scaled = if (raw.width > width) Bitmap.createScaledBitmap(raw, width, height, true) else raw
            val dir = File(filesDir, "shots/$sessionId").apply { mkdirs() }
            val file = File(dir, "$label.jpg")
            FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            if (scaled !== raw) scaled.recycle()
            raw.recycle()
            "shots/$sessionId/$label.jpg"
        }.onFailure { Log.w(TAG, "simpan tangkapan layar: ${it.message}") }.getOrNull()
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun captureBitmap(): Bitmap? {
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null
        val executor = Executors.newSingleThreadExecutor()
        runCatching {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        bitmap = runCatching {
                            val buffer = screenshot.hardwareBuffer
                            val copy = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                            buffer.close()
                            copy
                        }.getOrNull()
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        Log.w(TAG, "tangkapan layar gagal, kode $errorCode")
                        latch.countDown()
                    }
                }
            )
        }.onFailure { Log.w(TAG, "takeScreenshot: ${it.message}") }
        latch.await(2, TimeUnit.SECONDS)
        executor.shutdown()
        return bitmap
    }

    /** Menyisakan [keep] sesi tangkapan layar terbaru agar penyimpanan tidak penuh. */
    fun pruneShots(keep: Int = 10) {
        runCatching {
            File(filesDir, "shots").listFiles()
                ?.filter { it.isDirectory }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(keep)
                ?.forEach { it.deleteRecursively() }
        }
    }

    /** Node tombol "tutup semua" dari semua jendela Recent Apps. */
    private fun clearAllNodes(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { windows }.getOrNull().orEmpty().forEach { window ->
            runCatching { window.root }.getOrNull()?.let { roots.add(it) }
        }
        rootInActiveWindow?.let { roots.add(it) }
        for (root in roots) collectClearAll(root, found, 0)
        return found
    }

    private fun collectClearAll(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (depth > 40 || out.size >= 4) return
        // Jendela milik aplikasi ini tidak boleh ikut dicari.
        if (node.packageName?.toString() == packageName) return
        if (!node.isVisibleToUser) return
        val texts = listOfNotNull(node.text, node.contentDescription)
            .map { it.toString().lowercase().trim() }
            .filter { it.isNotEmpty() }
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        val byText = texts.any { text -> CLEAR_ALL_WORDS.any { word -> text.contains(word) } }
        val byId = id.contains("clear_all") || id.contains("clearall") || id.contains("dismiss_all")
        if (byText || byId) {
            out.add(node)
            return
        }
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            collectClearAll(child, out, depth + 1)
        }
    }

    /**
     * Mengunci layar kembali (Android 9+) lalu **memastikan** keyguard benar-benar
     * aktif.
     *
     * Dua hal membuat kunci layar tampak tidak bekerja: wakelock layar-terang dari
     * buka PIN (layar menyala lagi seketika) dan OEM yang menolak permintaan
     * pertama. Wakelock dilepas lebih dulu, aksinya diulang hingga tiga kali, dan
     * hasilnya diperiksa lewat `KeyguardManager`, bukan dari nilai balik aksi.
     */
    fun lockScreen(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        releaseWakeLock()
        val keyguard = getSystemService(KeyguardManager::class.java)
        var accepted = false
        repeat(3) {
            accepted = runCatching {
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            }.getOrDefault(false) || accepted
            var waited = 0L
            while (waited < 1_500L) {
                Thread.sleep(150L)
                waited += 150L
                if (keyguard?.isKeyguardLocked == true) return true
            }
        }
        if (keyguard == null) return accepted
        Log.w(TAG, "kunci layar tidak aktif setelah 3 percobaan")
        return false
    }

    // ------------------------------------------------------- buka kunci PIN

    /** Hasil percobaan buka kunci; `detail` ditampilkan di kartu Setelan. */
    data class UnlockResult(val unlocked: Boolean, val detail: String)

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
    fun enterKeyguardPin(pin: String): UnlockResult {
        val digits = pin.filter { it.isDigit() }
        if (digits.isEmpty()) return UnlockResult(false, "PIN kosong")

        val keyguard = getSystemService(KeyguardManager::class.java)
            ?: return UnlockResult(false, "KeyguardManager tidak tersedia")
        if (!keyguard.isKeyguardLocked) return UnlockResult(true, "perangkat sudah terbuka")

        // Sejak versi 1.9 aplikasi mengunci layar sendiri setelah pendaftaran, jadi
        // saat jadwal berikutnya tiba perangkat hampir selalu sedang tidur. Layar
        // harus benar-benar menyala lebih dulu: selama display mati, semua gestur
        // aksesibilitas dibuang sistem tanpa error — inilah sebab buka PIN gagal
        // walau sebelumnya (saat layar dibiarkan menyala) berjalan lancar.
        if (!wakeScreenForUnlock()) {
            val detail = "layar tidak mau menyala — gestur tidak bisa dikirim"
            Log.w(TAG, detail)
            return UnlockResult(false, detail)
        }

        // Sentuhan pertama sesudah layar dinyalakan dari kondisi mati sering dipakai
        // untuk membangunkan panel sentuh, jadi dibuang dulu agar geseran/ketukan
        // sungguhan tidak ikut tertelan.
        //
        // Hanya dikirim bila bantalan PIN BELUM tampil. Gestur ini tidak boleh
        // melintasi area keypad: sentuhan di atas tombol angka akan mengetik digit
        // palsu sehingga PIN yang terkirim tidak sama dengan PIN di Setelan.
        if (!hasDigitKey()) primeTouch()

        var detail = "keypad PIN tidak ditemukan"
        // Lima percobaan: layar kunci yang sedang memutar musik (Spotify dan
        // sejenisnya di latar belakang) menampilkan panel media yang menelan
        // geseran pembuka bantalan PIN. Panel itu perlu ditutup lebih dulu, dan
        // animasinya kadang baru selesai pada percobaan berikutnya.
        for (attempt in 1..5) {
            if (!keyguard.isKeyguardLocked) return UnlockResult(true, "perangkat terbuka")

            if (!hasDigitKey()) {
                Log.i(TAG, "keypad PIN belum tampil — buka bantalan (percobaan $attempt)")
                revealKeyguardBouncer(attempt)
                if (!hasDigitKey()) {
                    detail = "keypad PIN tidak tampil — layar kunci tertutup panel media/notifikasi"
                    continue
                }
            }

            if (!typeDigits(digits)) {
                detail = "tombol keypad tidak bisa ditekan (sentuhan ditolak)"
                Log.w(TAG, "percobaan $attempt: $detail")
                Thread.sleep(600L)
                continue
            }

            var rejected = false
            for (i in 0 until 24) {
                if (!keyguard.isKeyguardLocked) {
                    return UnlockResult(true, "PIN diterima, perangkat terbuka")
                }
                if (pinRejected()) {
                    rejected = true
                    break
                }
                Thread.sleep(250L)
            }
            if (rejected) {
                // Berhenti di sini: mengulang PIN salah bisa memicu jeda percobaan
                // atau penguncian perangkat pada sebagian OEM.
                detail = "PIN ditolak keyguard — periksa PIN kunci layar di Setelan"
                Log.w(TAG, detail)
                break
            }
            detail = "PIN dikirim tetapi perangkat tetap terkunci"
            Log.w(TAG, "percobaan $attempt: $detail")
            // Bersihkan sisa digit yang mungkin belum sempat terkirim sebelum ulang.
            pressKeypadDeleteAll()
            Thread.sleep(400L)
        }

        return UnlockResult(!keyguard.isKeyguardLocked, detail)
    }

    /**
     * Mengetik PIN dengan jeda yang cukup longgar.
     *
     * Versi sebelumnya memakai jeda 200 ms dan mengulang ketukan yang sama bila
     * aksi klik dilaporkan gagal. Dua hal itu membuat PIN salah masuk: pada keyguard
     * yang sibuk satu digit bisa terlewat, sementara ulangan ketukan bisa membuat
     * digit yang sama masuk dua kali. Sekarang sisa digit dibersihkan lebih dulu,
     * setiap ketukan diberi jeda 400 ms, dan ketukan yang gagal tidak diulang buta —
     * percobaan diulang dari awal dengan field yang sudah bersih.
     */
    private fun typeDigits(digits: String): Boolean {
        pressKeypadDeleteAll()
        Thread.sleep(200L)

        // Tunggu posisi tombol diam sekali saja sebelum mengetik: menekan saat
        // animasi bantalan masih berjalan membuat ketukan mendarat di tombol
        // tetangga. Pemeriksaan di luar loop agar pengetikan tidak tertunda panjang.
        if (!waitForKeypadSettled()) return false

        for ((index, digit) in digits.withIndex()) {
            if (!pressKeypadDigit(digit)) return false
            Thread.sleep(if (index == digits.lastIndex) 450L else 400L)
        }
        // Sebagian keyguard memakai tombol centang/enter, sebagian membuka otomatis.
        pressKeypadConfirm()
        Thread.sleep(300L)
        return true
    }

    /**
     * Menunggu sampai tata letak bantalan PIN tidak berubah lagi. Dipakai sebelum
     * menekan tombol sehingga PIN tidak diketik saat bantalan masih bergeser.
     */
    private fun waitForKeypadSettled(timeoutMs: Long = 1_500L): Boolean {
        var last: Rect? = null
        var waited = 0L
        while (waited < timeoutMs) {
            val bounds = Rect()
            val node = keypadNodes("1").firstOrNull()
            if (node != null) {
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty && bounds == last) return true
                last = Rect(bounds)
            }
            Thread.sleep(150L)
            waited += 150L
        }
        return hasDigitKey()
    }

    /**
     * Menghapus digit yang sudah terlanjur masuk, supaya percobaan berikutnya
     * tidak mengetik PIN ganda (yang otomatis dianggap salah).
     */
    private fun pressKeypadDeleteAll() {
        if (!hasDigitKey()) return
        val words = listOf("delete", "hapus", "backspace", "⌫")
        val size = screenSize()
        val node = keypadNodes(null).firstOrNull { candidate ->
            val bounds = Rect().also { candidate.getBoundsInScreen(it) }
            // Tombol hapus adalah satu tombol kecil. Node besar adalah wadah keypad
            // atau panel; mengekliknya berulang bisa menekan tombol angka lain.
            if (bounds.isEmpty) return@firstOrNull false
            if (bounds.width() > size.x * 0.4f || bounds.height() > size.y * 0.12f) return@firstOrNull false
            val text = listOfNotNull(candidate.text, candidate.contentDescription)
                .joinToString(" ")
                .lowercase()
            words.any { text.contains(it) }
        } ?: return
        repeat(12) {
            if (!clickNode(node)) return
            Thread.sleep(80L)
        }
    }

    private fun hasDigitKey(): Boolean = keypadNodes("1").isNotEmpty()

    /**
     * Menyalakan display dari kondisi tidur lalu menunggu sampai benar-benar
     * interaktif. Wakelock ini jaring pengaman: jalur utama tetap
     * `setTurnScreenOn` di WakeActivity, tetapi pada banyak perangkat display baru
     * siap beberapa detik setelah permintaan bangun. Wakelock sengaja dibiarkan
     * habis sendiri (30 detik) agar layar tidak sempat mati lagi saat PIN diketik.
     */
    /**
     * Wakelock layar-terang yang dipakai saat menyalakan display untuk buka PIN.
     * Harus dilepas sebelum mengunci layar: selama dipegang, layar tetap menyala
     * sehingga permintaan kunci layar tampak "tidak bekerja" (terlihat di One UI).
     */
    private var unlockWakeLock: PowerManager.WakeLock? = null

    /** Melepas wakelock layar-terang dari buka PIN. */
    fun releaseWakeLock() {
        runCatching { unlockWakeLock?.takeIf { it.isHeld }?.release() }
        unlockWakeLock = null
    }

    private fun wakeScreenForUnlock(): Boolean {
        val power = getSystemService(PowerManager::class.java) ?: return true
        if (power.isInteractive) return true

        runCatching {
            @Suppress("DEPRECATION")
            power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "OradoAuto:unlock"
            ).also { lock ->
                lock.acquire(30_000L)
                unlockWakeLock = lock
            }
        }.onFailure { Log.w(TAG, "wakelock buka kunci: ${it.message}") }

        var waited = 0L
        while (!power.isInteractive && waited < 8_000L) {
            Thread.sleep(150L)
            waited += 150L
        }
        Log.i(TAG, "layar interaktif=${power.isInteractive} setelah $waited ms")
        if (!power.isInteractive) return false
        // Panel sentuh biasanya baru siap sesaat setelah display menyala.
        Thread.sleep(400L)
        return true
    }

    /**
     * Membangunkan lapisan sentuh lewat geseran kecil di pojok bawah layar.
     * Tidak menekan tombol apa pun dan tidak mengubah tampilan.
     */
    private fun primeTouch() {
        repeat(2) {
            val size = screenSize()
            // Hanya di strip status bar (y 0,03) dengan gerakan horizontal, yang
            // tidak melakukan aksi apa pun. Geseran vertikal di sini akan membuka
            // panel notifikasi, sedangkan geseran di tengah layar melintasi baris
            // tombol angka keypad dan mengetik digit palsu.
            val path = Path().apply {
                moveTo(size.x * 0.30f, size.y * 0.03f)
                lineTo(size.x * 0.36f, size.y * 0.03f)
            }
            runCatching { dispatch(path, 90L) }
            Thread.sleep(180L)
        }
    }

    /**
     * Membuka bantalan PIN pada layar kunci.
     *
     * Layar kunci yang sedang memutar media (Spotify dan sejenisnya) menampilkan
     * panel pemutar di bagian tengah/atas, sehingga geseran dari tengah layar
     * hanya menggeser panel itu dan bantalan PIN tidak pernah muncul — inilah
     * sebab buka PIN gagal hanya ketika ada musik di latar belakang. Karena itu
     * geseran dimulai dari bawah layar, dan bila masih gagal panel media ditutup
     * lebih dulu dengan ketukan di area jam, lalu digeser lagi.
     */
    private fun revealKeyguardBouncer(attempt: Int) {
        when ((attempt - 1) % 3) {
            0 -> swipeUpFromBottom(0.95, 0.42)
            1 -> {
                tapFraction(0.5, 0.30)
                Thread.sleep(350L)
                swipeUpFromBottom(0.92, 0.35)
            }
            else -> {
                swipeUpFromBottom(0.90, 0.62)
                Thread.sleep(300L)
                swipeUpFromBottom(0.88, 0.28)
            }
        }
        Thread.sleep(450L)
    }

    private fun swipeUpFromBottom(fromY: Double, toY: Double) {
        val size = screenSize()
        val path = Path().apply {
            moveTo(size.x * 0.5f, size.y * fromY.toFloat())
            lineTo(size.x * 0.5f, size.y * toY.toFloat())
        }
        val sent = dispatch(path, 420L)
        Log.i(TAG, "geser layar kunci ${fromY}→${toY} terkirim=$sent")
        Thread.sleep(320L)
    }

    private fun tapFraction(fx: Double, fy: Double) {
        val size = screenSize()
        tapAt((size.x * fx).toFloat(), (size.y * fy).toFloat())
    }

    /**
     * Pesan kesalahan PIN pada keyguard ("PIN salah", "coba lagi", dsb.). Dipakai
     * agar percobaan berulang berhenti sebelum perangkat mengunci sementara.
     */
    private fun pinRejected(): Boolean {
        val words = listOf(
            "salah", "incorrect", "wrong", "try again", "coba lagi",
            "tidak valid", "terlalu banyak"
        )
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { windows }.getOrNull().orEmpty().forEach { window ->
            val pkg = runCatching { window.root?.packageName?.toString() }.getOrNull().orEmpty()
            // Hanya pesan dari SystemUI/keyguard, supaya teks aplikasi lain tidak
            // disangka PIN salah.
            val system = pkg.contains("systemui", true) || pkg.contains("keyguard", true) ||
                pkg.contains("lockscreen", true) || pkg == "android"
            if (!system) return@forEach
            runCatching { window.root }.getOrNull()?.let { roots.add(it) }
        }
        return roots.any { containsAny(it, words, 0) }
    }

    private fun containsAny(node: AccessibilityNodeInfo, words: List<String>, depth: Int): Boolean {
        if (depth > 30) return false
        val text = listOfNotNull(node.text, node.contentDescription)
            .joinToString(" ")
            .lowercase()
        if (text.isNotEmpty() && words.any { text.contains(it) }) return true
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            if (containsAny(child, words, depth + 1)) return true
        }
        return false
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

    /**
     * Klik node lewat ACTION_CLICK lebih dulu (tidak bergantung pada lapisan
     * sentuh), lalu jatuh ke ketukan di tengah kotak node bila aksi ditolak.
     */
    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        val clicked = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }.getOrDefault(false)
        if (clicked) return true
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
        // Jendela milik aplikasi ini (panel rekam, kartu Ketik) tidak boleh ikut
        // dicari: label seperti "1 langkah" bisa disangka tombol keypad sehingga
        // PIN tidak pernah sampai ke keyguard.
        if (node.packageName?.toString() == packageName) return
        if (!node.isVisibleToUser) return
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
        log: (String) -> Unit,
        shot: ((String) -> Unit)? = null
    ): Boolean {
        var warnedCovered = false
        for ((index, step) in steps.withIndex()) {
            // Ketukan terekam berbasis koordinat, jadi bila layar sudah berpindah ke
            // aplikasi lain, langkah berikutnya akan menekan UI aplikasi itu. Berhenti
            // dan laporkan, bukan melanjutkan skenario di tempat yang salah.
            var front = foregroundPackage()
            if (!isFlowSurface(front, targetPackage)) {
                // Jendela lain sering hanya muncul sesaat: animasi perpindahan
                // halaman, dialog sistem, atau halaman baru yang masih memuat.
                // Dulu kondisi itu langsung membatalkan alur, sehingga pendaftaran
                // berhenti di tengah tanpa kesempatan jendela ORADO kembali.
                for (attempt in 1..4) {
                    Thread.sleep(400L)
                    front = foregroundPackage()
                    if (isFlowSurface(front, targetPackage)) {
                        log("     layar sesaat menampilkan \"$front\" — dilanjutkan setelah ${attempt * 400} ms")
                        break
                    }
                }
            }
            if (!isFlowSurface(front, targetPackage)) {
                shot?.invoke("10-langkah-%02d-batal".format(index + 1))
                log("     DIHENTIKAN: \"$front\" tampil di depan, bukan $targetPackage — ketukan tidak dikirim")
                return false
            }
            log("  ${index + 1}. ${step.describe()}")
            try {
                when (step.type) {
                    "tap" -> {
                        // Benda yang menghalangi sensor di atas layar bisa muncul di
                        // tengah alur (ponsel dimasukkan saku, layar terlipat). Ketukan
                        // sesudahnya hilang tanpa error, jadi periksa sebelum menekan.
                        if (!waitForProximityClear(1_500L, null)) {
                            if (!warnedCovered) {
                                warnedCovered = true
                                log("     sensor di atas layar tertutup — ketukan bisa dibuang sistem (perlindungan sentuhan tidak sengaja)")
                            }
                        }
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
            // Tangkapan layar tiap langkah: dari sini terlihat apakah halaman yang
            // benar sudah terbuka sebelum ketukan berikutnya dikirim.
            shot?.invoke("10-langkah-%02d-%s".format(index + 1, step.type))
        }
        return true
    }

    /**
     * Boleh menerima ketukan bila yang di depan adalah aplikasi target, aplikasi
     * ini sendiri, atau lapisan sistem (keyguard, dialog izin, peluncur).
     */
    private fun isFlowSurface(front: String?, targetPackage: String): Boolean {
        if (front.isNullOrEmpty()) return true
        if (front == targetPackage || front == packageName) return true
        val lower = front.lowercase()
        if (lower == "android") return true
        return SYSTEM_SURFACES.any { lower.contains(it) }
    }
}
