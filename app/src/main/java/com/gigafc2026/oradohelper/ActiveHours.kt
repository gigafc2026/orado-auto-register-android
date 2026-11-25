package com.gigafc2026.oradohelper

import java.util.Calendar

/**
 * Jendela jam aktif aplikasi.
 *
 * Di luar 08.30–21.30 WIB penjadwal masuk **mode tidur**: wakelock CPU dan layar
 * dilepas, putaran pemeriksaan 100 ms berhenti, dan aplikasi hanya dibangunkan
 * sebentar oleh alarm pada awal jendela aktif berikutnya. Tanpa ini wakelock CPU
 * dipegang 24 jam sehingga ponsel tidak pernah benar-benar tidur.
 *
 * Jam selalu memakai WIB (GMT+7), sama seperti seluruh jadwal di aplikasi ini,
 * bukan zona waktu perangkat.
 */
object ActiveHours {

    /** 08.30 WIB. */
    const val START_MINUTE = 8 * 60 + 30

    /** 21.30 WIB — mulai mode tidur. */
    const val END_MINUTE = 21 * 60 + 30

    /**
     * Alarm dibangunkan sebelum jendela aktif. Alarm inexact (bila izin alarm
     * presisi tidak diberikan) bisa tertunda belasan menit, jadi jangan bangun
     * tepat pada 08.30.
     */
    const val WAKE_LEAD_MS = 10 * 60_000L

    fun windowText(): String = "08.30–21.30 WIB"

    /** Menit sejak tengah malam WIB. */
    fun minuteOfDay(at: Long): Int {
        val cal = Calendar.getInstance(TimeSync.zone).apply { timeInMillis = at }
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    /** true bila [at] berada di dalam jendela aktif. */
    fun isActive(at: Long): Boolean {
        val minute = minuteOfDay(at)
        return minute >= START_MINUTE && minute < END_MINUTE
    }

    /** Awal jendela aktif berikutnya (epoch ms); hari ini bila belum lewat 08.30. */
    fun nextStart(at: Long): Long {
        val cal = Calendar.getInstance(TimeSync.zone).apply {
            timeInMillis = at
            set(Calendar.HOUR_OF_DAY, START_MINUTE / 60)
            set(Calendar.MINUTE, START_MINUTE % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= at) add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun nextStartText(at: Long): String = TimeSync.clockText(nextStart(at), "dd MMM HH:mm")
}
