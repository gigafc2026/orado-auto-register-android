package com.gigafc2026.oradohelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Memeriksa jadwal tiap 20 detik dan menjalankan skenario akun yang waktunya tiba.
 * Berjalan sebagai layanan latar depan agar tidak dimatikan sistem.
 */
class SchedulerService : Service() {

    companion object {
        private const val TAG = "OradoAuto"
        private const val CHANNEL_ID = "orado_scheduler"
        private const val NOTIFICATION_ID = 1001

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

    private val handler = Handler(Looper.getMainLooper())
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val tick = object : Runnable {
        override fun run() {
            runCatching { checkSchedules() }.onFailure { Log.e(TAG, "tick: ${it.message}") }
            handler.postDelayed(this, 20_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Penjadwal aktif — menunggu waktu jadwal"))
        running = true
        handler.postDelayed(tick, 4_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun checkSchedules() {
        val config = Store.load(this)
        val now = Calendar.getInstance()
        val dayIndex = now.get(Calendar.DAY_OF_WEEK) - 1
        val minutesNow = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val dateKey = dateFormat.format(now.time)
        var changed = false

        for (schedule in config.schedules) {
            if (!schedule.enabled) continue
            val account = config.accounts.firstOrNull { it.id == schedule.accountId && it.enabled } ?: continue
            if (dayIndex !in schedule.days) continue

            val target = schedule.hour * 60 + schedule.minute
            val late = minutesNow - target
            if (late < 0 || late > config.catchUpMinutes) continue

            val slot = "$dateKey ${schedule.timeText()}"
            if (schedule.lastSlotKey == slot) continue
            schedule.lastSlotKey = slot
            changed = true

            Log.i(TAG, "jadwal ${schedule.label} (${schedule.timeText()}) untuk ${account.label}")
            Runner.run(this, account, "jadwal ${schedule.timeText()}")
        }

        if (changed) Store.save(this, config)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Penjadwal Orado",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Menjalankan skenario login dan pendaftaran turnamen sesuai jadwal"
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
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("Orado Auto Helper")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }
}
