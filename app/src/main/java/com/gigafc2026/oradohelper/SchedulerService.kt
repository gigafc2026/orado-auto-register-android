package com.gigafc2026.oradohelper

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Penjadwal pendaftaran turnamen.
 *
 * Alur:
 * 1. 5 menit sebelum jadwal, layar dibangunkan (wakelock + WakeActivity) dan
 *    keyguard ditutup, lalu ORADO dibuka/dipanaskan. Tanpa langkah ini, saat
 *    layar mati atau terkunci Android menahan ORADO di belakang keyguard dan
 *    ketukan aksesibilitas tidak pernah sampai.
 * 2. Tepat pada jam jadwal (presisi detik), flow "Daftar turnamen" dijalankan.
 * 3. Bila klik pertama baru bisa dikirim lebih dari `registerToleranceSeconds`
 *    (bawaan 1 menit) setelah jadwal, pendaftaran dibatalkan dan dicatat "terlambat";
 *    tidak ada ketukan yang dikirim.
 *
 * Login tidak dijalankan sama sekali karena sesi ORADO diasumsikan masih aktif.
 */
class SchedulerService : Service() {

    companion object {
        private const val TAG = "OradoAuto"
        private const val CHANNEL_ID = "orado_scheduler"
        private const val NOTIFICATION_ID = 1001

        /** Putaran pemeriksaan; 100 ms agar klik sedekat mungkin dengan detik jadwal. */
        private const val TICK_MS = 100L

        /**
         * Putaran saat mode tidur. Tidak ada wakelock yang dipegang, jadi putaran ini
         * hanya memeriksa jam bila perangkat kebetulan bangun; alarm yang menjadi
         * penentu kapan jendela aktif berikutnya dimulai.
         */
        private const val SLEEP_TICK_MS = 5 * 60_000L

        /** Aksi alarm yang membangunkan penjadwal pada awal jendela aktif. */
        private const val ACTION_WAKE = "com.gigafc2026.oradohelper.action.WAKE"

        /** Aplikasi target dibuka 5 menit sebelum jam jadwal. */
        private const val PREWARM_LEAD_MS = 300_000L

        /** Batas umur jadwal lewat untuk masih dicatat sebagai terlewat (setelah toleransi). */
        private const val MISS_GRACE_MS = 60_000L

        /**
         * Batas waktu wakelock layar; dilepas lebih awal setelah pendaftaran selesai.
         * Harus lebih panjang dari [PREWARM_LEAD_MS] agar layar tidak mati di tengah
         * pendaftaran yang baru dimulai tepat pada jam jadwal. 8 menit = prewarm 5
         * menit + jendela pendaftaran (toleransi 1 menit) + tunda 15 detik setelah
         * daftar + sisa waktu untuk membuka kunci layar.
         */
        private const val WAKE_TIMEOUT_MS = 480_000L

        @Volatile
        var running: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, SchedulerService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            context.getSharedPreferences("orado", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("scheduler_wanted", true)
                .apply()
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SchedulerService::class.java))
            context.getSharedPreferences("orado", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("scheduler_wanted", false)
                .apply()
        }
    }

    private class Slot(val targetAt: Long) {
        var prewarmed = false
        var started = false
    }

    private val slots = HashMap<String, Slot>()
    // Jadwal, log, dan riwayat selalu memakai WIB, bukan zona waktu perangkat.
    private val dateFormat = TimeSync.format("yyyy-MM-dd")
    private val clockFormat = TimeSync.format("HH:mm:ss.SSS")

    private var cachedConfig: AppConfig? = null
    private var cachedAt = 0L

    @Volatile
    private var alive = false
    private var planner: Thread? = null
    private var screenLock: PowerManager.WakeLock? = null

    /** Kunci tunggu thread penjadwal; alarm jendela aktif membangunkan lewat [ACTION_WAKE]. */
    private val sleepLock = Object()

    /** true selama berada di luar jam aktif 08.30–21.30 WIB (mode tidur). */
    @Volatile
    private var sleeping = false

    /** true selama jendela aktif berjalan dan wakelock CPU sudah dipegang. */
    @Volatile
    private var awake = false

    /** Waktu alarm jendela aktif yang sedang terpasang (0 bila belum ada). */
    @Volatile
    private var wakeAlarmAt = 0L

    /**
     * Wakelock CPU. Tanpa ini thread penjadwal ikut tidur saat layar mati/Doze,
     * sehingga prewarm 5 menit sebelum jadwal bisa terlewat sama sekali dan
     * pendaftaran baru dikerjakan setelah jadwal lewat. Dilepas di onDestroy.
     */
    private var cpuLock: PowerManager.WakeLock? = null

    /** Pengunci status sinkronisasi jam agar tidak ada dua pengukuran serentak. */
    private val syncLock = Any()
    private var syncing = false
    private var lastSyncAttemptAt = 0L
    private var lastSyncOkAt = 0L

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(
            NOTIFICATION_ID,
            buildNotification(
                if (ActiveHours.isActive(TimeSync.now())) {
                    "Penjadwal aktif (${ActiveHours.windowText()})"
                } else {
                    "Mode tidur — aktif ${ActiveHours.windowText()}"
                }
            )
        )
        running = true
        alive = true
        // Wakelock CPU dan koreksi jam sengaja tidak diambil di sini: putaran
        // penjadwal yang menentukan, karena di luar jam aktif perangkat harus
        // boleh tidur seperti biasa. Koreksi jam tetap dilakukan sekali saat
        // jendela aktif benar-benar dimulai.
        planner = Thread({ loop() }, "orado-planner").apply {
            isDaemon = true
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_WAKE) {
            Log.i(TAG, "alarm jendela aktif — memeriksa ulang jam")
            synchronized(sleepLock) { sleepLock.notifyAll() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false
        synchronized(sleepLock) { sleepLock.notifyAll() }
        planner?.interrupt()
        planner = null
        running = false
        cancelWakeAlarm()
        releaseWake()
        releaseCpu()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------ penjadwal

    private fun loop() {
        while (alive) {
            try {
                if (ActiveHours.isActive(TimeSync.now())) {
                    wakeUp()
                    tick()
                } else {
                    sleepNow()
                }
            } catch (err: Exception) {
                Log.e(TAG, "tick: ${err.message}")
            }
            // Tunggu dengan batas waktu, bukan memutar CPU: saat tidur tidak ada
            // wakelock yang dipegang sehingga ponsel bisa masuk Doze, dan alarm
            // awal jendela aktif membangunkan thread ini lebih awal.
            synchronized(sleepLock) {
                if (!alive) return
                try {
                    sleepLock.wait(if (sleeping) SLEEP_TICK_MS else TICK_MS)
                } catch (ignored: InterruptedException) {
                    // onDestroy menandai alive = false; periksa di putaran berikutnya.
                }
            }
        }
    }

    /**
     * Di luar 08.30–21.30 WIB: lepas wakelock layar dan CPU, hentikan putaran 100 ms,
     * lalu pasang alarm pada awal jendela aktif berikutnya. Mode tidur tidak
     * menghentikan layanan latar depan — cukup melepas penahan daya — supaya
     * penjadwal bisa bangun sendiri tanpa perlu dibuka pengguna.
     */
    private fun sleepNow() {
        // Jangan lepas penahan daya saat pendaftaran masih berjalan; putaran
        // berikutnya akan mengulang pemeriksaan setelah Runner selesai.
        if (Runner.busy) return

        val entering = !sleeping
        sleeping = true
        awake = false
        releaseWake()
        releaseCpu()

        if (entering) {
            val resume = ActiveHours.nextStartText(TimeSync.now())
            setStatus("Mode tidur — hemat baterai, aktif lagi $resume")
            Log.i(TAG, "mode tidur: di luar ${ActiveHours.windowText()}, aktif lagi $resume")
        }
        scheduleWakeAlarm()
    }

    /** Kembali ke dalam jendela aktif: ambil lagi wakelock CPU dan koreksi jam. */
    private fun wakeUp() {
        if (awake) return

        awake = true
        sleeping = false
        cancelWakeAlarm()
        holdCpu()
        setStatus("Penjadwal aktif (${ActiveHours.windowText()})")
        Log.i(TAG, "mode aktif: ${ActiveHours.windowText()}")
        // Jam perangkat bisa melenceng belasan detik; koreksi sekali saat jendela
        // aktif dimulai supaya prewarm dan ketukan tidak memakai jam yang salah.
        requestSync("jendela aktif")
    }

    /** Alarm pada awal jendela aktif berikutnya; sekaligus jaring pengaman bila layanan mati. */
    private fun scheduleWakeAlarm() {
        val now = TimeSync.now()
        val startAt = ActiveHours.nextStart(now)
        val ideal = startAt - ActiveHours.WAKE_LEAD_MS
        // Di dalam 10 menit sebelum jendela aktif alarm pertama sudah lewat:
        // pasang alarm kedua tepat pada awal jendela, jangan menggeser alarm
        // terus-menerus 30 detik ke depan sehingga tidak pernah berbunyi.
        val triggerAt = if (ideal > now + 30_000L) ideal else startAt
        if (triggerAt <= now) return
        // Alarm yang sama tidak perlu dipasang ulang tiap putaran mode tidur.
        if (wakeAlarmAt == triggerAt) return
        runCatching {
            val power = getSystemService(AlarmManager::class.java)
            val pending = wakePendingIntent()
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || power.canScheduleExactAlarms()) {
                    power.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                } else {
                    // Izin alarm presisi tidak diberikan: alarm tetap dikirim, hanya
                    // bisa tertunda beberapa menit — sebab itu dibangunkan 10 menit lebih awal.
                    power.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                }
            } catch (err: SecurityException) {
                power.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            }
            wakeAlarmAt = triggerAt
            Log.i(TAG, "alarm jendela aktif dipasang ${TimeSync.clockText(triggerAt)}")
        }.onFailure { Log.e(TAG, "alarm jendela aktif: ${it.message}") }
    }

    private fun cancelWakeAlarm() {
        wakeAlarmAt = 0L
        runCatching {
            getSystemService(AlarmManager::class.java)?.cancel(wakePendingIntent())
        }.onFailure { Log.e(TAG, "batal alarm: ${it.message}") }
    }

    private fun wakePendingIntent(): PendingIntent {
        val intent = Intent(this, SchedulerService::class.java).setAction(ACTION_WAKE)
        return PendingIntent.getForegroundService(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun tick() {
        val config = currentConfig()
        val now = TimeSync.now()
        val toleranceMs = config.registerToleranceSeconds.coerceIn(1, 60) * 1000L
        pruneSlots(now)

        for (schedule in config.schedules) {
            if (!schedule.enabled) continue
            val account = config.accounts.firstOrNull { it.id == schedule.accountId && it.enabled } ?: continue

            for ((targetAt, dateKey) in candidates(schedule, now)) {
                // Koreksi jam beberapa menit sebelum jadwal (bawaan 5 menit, bisa
                // diubah di Setelan). Dilakukan sebelum prewarm agar selisih jam
                // sekaligus terlihat di Riwayat pendaftaran yang akan berjalan.
                // Nilai di bawah prewarm + 1 menit dinaikkan, supaya koreksi jam
                // selalu selesai sebelum ORADO dibuka.
                val syncLeadMs = maxOf(
                    config.syncLeadSeconds.coerceIn(10, 3_600) * 1000L,
                    PREWARM_LEAD_MS + 60_000L
                )
                if (now >= targetAt - syncLeadMs && now < targetAt - 3_000L) {
                    requestSync("jadwal ${schedule.timeText()}")
                }
                if (now < targetAt - PREWARM_LEAD_MS) continue

                val slotKey = "$dateKey ${schedule.timeText()}"
                if (schedule.lastSlotKey == slotKey) continue

                if (now > targetAt + toleranceMs) {
                    recordMissed(schedule, account, targetAt, now, toleranceMs)
                    continue
                }

                val key = "${schedule.id}|$targetAt"
                val slot = slots.getOrPut(key) { Slot(targetAt) }
                if (slot.started) continue

                if (now < targetAt) {
                    if (!slot.prewarmed) {
                        slot.prewarmed = true
                        wakeScreen()
                        WakeActivity.launch(this, config.targetPackage)
                        Log.i(TAG, "prewarm ${schedule.label}: bangunkan layar + buka ${config.targetPackage}")
                        setStatus("Menyiapkan ORADO untuk ${account.label} (${schedule.timeText()})")
                    }
                    continue
                }

                val started = Runner.register(
                    context = this,
                    account = account,
                    targetAt = targetAt,
                    toleranceMs = toleranceMs,
                    trigger = "jadwal ${schedule.timeText()}",
                    alreadyPrewarmed = slot.prewarmed
                ) { entry -> onRunFinished(entry) }

                if (started) {
                    slot.started = true
                    markSlot(schedule.id, slotKey)
                    setStatus("Mendaftarkan ${account.label} (${schedule.timeText()})")
                }
            }
        }
    }

    /** Jam jadwal untuk hari ini dan besok, agar jadwal lewat tengah malam tetap tertangani. */
    private fun candidates(schedule: Schedule, now: Long): List<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        val cal = Calendar.getInstance(TimeSync.zone)
        for (offset in 0..1) {
            cal.timeInMillis = now
            cal.add(Calendar.DAY_OF_YEAR, offset)
            val dayIndex = cal.get(Calendar.DAY_OF_WEEK) - 1
            if (dayIndex !in schedule.days) continue
            cal.set(Calendar.HOUR_OF_DAY, schedule.hour)
            cal.set(Calendar.MINUTE, schedule.minute)
            cal.set(Calendar.SECOND, schedule.second)
            cal.set(Calendar.MILLISECOND, 0)
            out.add(cal.timeInMillis to dateFormat.format(cal.time))
        }
        return out
    }

    /**
     * Jadwal sudah lewat toleransi tanpa sempat dijalankan. Dicatat sekali agar
     * pengguna tahu pendaftaran tidak dikirim, lalu slot ditandai selesai.
     */
    private fun recordMissed(
        schedule: Schedule,
        account: Account,
        targetAt: Long,
        now: Long,
        toleranceMs: Long
    ) {
        val lateMs = now - targetAt
        if (lateMs > toleranceMs + MISS_GRACE_MS) return

        markSlot(schedule.id, "${dateFormat.format(Date(targetAt))} ${schedule.timeText()}")
        val entry = RunEntry(
            id = Store.newId("run"),
            accountLabel = account.label,
            startedAt = now,
            status = "late",
            message = "Dilewati: jadwal ${schedule.timeText()} sudah lewat ${lateMs / 1000.0} detik (batas ${toleranceMs / 1000} detik)",
            lines = listOf(
                "${clockFormat.format(Date(targetAt))} jadwal ${schedule.timeText()} untuk \"${account.label}\"",
                "${clockFormat.format(Date(now))} pendaftaran tidak dijalankan karena melewati batas $toleranceMs ms",
                "Tidak ada ketukan yang dikirim ke ORADO"
            )
        )
        runCatching { Store.addRun(this, entry) }
        setStatus("Terlambat ${lateMs / 1000.0} detik — ${account.label} dilewati")
        Log.i(TAG, entry.message)
    }

    /**
     * Menyalakan layar walau perangkat sedang tidur. Flag ACQUIRE_CAUSES_WAKEUP
     * sudah deprecated sejak API 17 tetapi masih berfungsi, dan tidak ada
     * alternatifnya dari dalam Service: window flag hanya berlaku untuk Activity.
     * Wakelock dilepas setelah pendaftaran selesai atau setelah [WAKE_TIMEOUT_MS].
     */
    private fun wakeScreen() {
        if (screenLock?.isHeld == true) return
        runCatching {
            val power = getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            val lock = power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "OradoAuto:register"
            )
            lock.acquire(WAKE_TIMEOUT_MS)
            screenLock = lock
        }.onFailure { Log.e(TAG, "wakelock: ${it.message}") }
    }

    private fun releaseWake() {
        runCatching { screenLock?.takeIf { it.isHeld }?.release() }
            .onFailure { Log.e(TAG, "lepas wakelock: ${it.message}") }
        screenLock = null
    }

    /** Menahan CPU tetap bangun selama penjadwal berjalan agar jadwal tidak terlewat. */
    private fun holdCpu() {
        if (cpuLock?.isHeld == true) return
        runCatching {
            val power = getSystemService(PowerManager::class.java)
            cpuLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OradoAuto:cpu").apply {
                setReferenceCounted(false)
                acquire()
            }
            Log.i(TAG, "wakelock CPU aktif — jadwal tetap diperiksa saat layar mati")
        }.onFailure { Log.e(TAG, "wakelock cpu: ${it.message}") }
    }

    private fun releaseCpu() {
        runCatching { cpuLock?.takeIf { it.isHeld }?.release() }
            .onFailure { Log.e(TAG, "lepas wakelock cpu: ${it.message}") }
        cpuLock = null
    }

    private fun onRunFinished(entry: RunEntry) {
        releaseWake()
        val text = when (entry.status) {
            "ok" -> "Pendaftaran ${entry.accountLabel} selesai"
            "late" -> "${entry.accountLabel} dilewati: ${entry.message}"
            else -> "${entry.accountLabel} gagal: ${entry.message}"
        }
        setStatus(text)
        Log.i(TAG, text)
    }

    private fun markSlot(scheduleId: String, slotKey: String) {
        runCatching {
            val fresh = Store.load(this)
            val target = fresh.schedules.firstOrNull { it.id == scheduleId } ?: return
            target.lastSlotKey = slotKey
            Store.save(this, fresh)
            cachedConfig = null
        }.onFailure { Log.e(TAG, "markSlot: ${it.message}") }
    }

    /**
     * Meminta koreksi jam di thread terpisah.
     *
     * Tidak dijalankan berulang: satu pengukuran berjalan pada satu waktu, hasil
     * yang masih segar (kurang dari 2 menit) dipakai ulang, dan percobaan yang baru
     * gagal tidak diulang dalam 15 detik agar jadwal tidak dibanjiri permintaan.
     */
    private fun requestSync(reason: String) {
        synchronized(syncLock) {
            if (syncing) return
            val now = TimeSync.now()
            if (TimeSync.state?.ok == true && now - lastSyncOkAt < 120_000L) return
            if (now - lastSyncAttemptAt < 15_000L) return
            lastSyncAttemptAt = now
            syncing = true
        }
        Thread({
            val result = runCatching { TimeSync.calibrate(reason) }.getOrNull()
            synchronized(syncLock) {
                syncing = false
                if (result?.ok == true) lastSyncOkAt = TimeSync.now()
            }
            if (result == null) return@Thread
            runCatching { TimeSync.saveSummary(this, result) }
            if (!result.ok) {
                Log.w(TAG, "sinkronisasi jam gagal: ${result.summary()}")
                return@Thread
            }
            if (kotlin.math.abs(result.offsetMs) > TimeSync.WARN_OFFSET_MS) {
                Log.w(TAG, "jam perangkat meleset ${result.offsetText()} — dikoreksi dengan ${result.source}")
            }
            if (!Runner.busy) setStatus("Jam: ${result.summary()}")
        }, "orado-timesync").start()
    }

    private fun pruneSlots(now: Long) {
        slots.entries.removeAll { now - it.value.targetAt > 15 * 60_000L }
    }

    private fun currentConfig(): AppConfig {
        val now = System.currentTimeMillis()
        val cached = cachedConfig
        if (cached != null && now - cachedAt < 1_000L) return cached
        val fresh = Store.load(this)
        cachedConfig = fresh
        cachedAt = now
        return fresh
    }

    private fun setStatus(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Penjadwal Orado",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mengklik daftar turnamen tepat pada jam jadwal"
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Orado Metro")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }
}
