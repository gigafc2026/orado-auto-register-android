package com.gigafc2026.oradohelper

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Acuan waktu tunggal aplikasi: **WIB** dan jam yang sudah dikoreksi.
 *
 * Ponsel keluaran 2020 sering menyimpang belasan detik karena sinkronisasi waktu
 * bawaan Android tidak berjalan (jaringan lambat, Doze, atau "tanggal & waktu
 * otomatis" dimatikan). Jadwal pendaftaran dihitung dari jam perangkat, jadi
 * kesalahan 15 detik langsung menggeser seluruh ketukan.
 *
 * Modul ini tidak memakai layanan berbayar:
 * 1. **NTP** (`time.google.com`, `pool.ntp.org`, `time.cloudflare.com`) — akurasi
 *    puluhan milidetik, port UDP 123.
 * 2. **Cadangan HTTPS `Date`** — dipakai bila UDP 123 diblokir operator; server
 *    hanya menyebut detik, jadi ketelitiannya ±1 detik.
 * 3. **Jam monoton** (`SystemClock.elapsedRealtime()`) — setelah selisih diketahui
 *    sekali, waktu berjalan di atas jam monoton, sehingga jam dinding yang bergeser
 *    sendiri (atau disetel ulang) tidak lagi menggeser jadwal.
 *
 * Semua perhitungan jadwal, log, dan riwayat memakai zona [ZONE_ID] (WIB, GMT+7),
 * bukan zona waktu perangkat.
 */
object TimeSync {
    private const val TAG = "OradoAuto"

    /** Zona waktu yang dipakai seluruh jadwal, log, dan riwayat. */
    const val ZONE_ID = "Asia/Jakarta"

    val zone: TimeZone get() = TimeZone.getTimeZone(ZONE_ID)

    /** Selisih di atas nilai ini dicatat sebagai peringatan karena mengganggu akurasi. */
    const val WARN_OFFSET_MS = 5_000L

    private const val NTP_EPOCH_DELTA = 2_208_988_800L
    private const val NTP_PORT = 123
    private const val NTP_TIMEOUT_MS = 1_500
    private const val HTTP_TIMEOUT_MS = 3_000

    private val NTP_HOSTS = listOf("time.google.com", "pool.ntp.org", "time.cloudflare.com")
    private val HTTP_URLS = listOf(
        "https://www.google.com/generate_204",
        "https://cloudflare.com/cdn-cgi/trace"
    )

    private const val PREF = "orado"
    private const val KEY_SUMMARY = "time_summary"

    /**
     * Hasil satu kali pengukuran jam.
     *
     * @param offsetMs jam sebenarnya dikurangi jam perangkat pada saat pengukuran.
     * @param precisionMs perkiraan ketelitian sumber acuan (NTP ±60 ms, HTTPS ±1 dtk).
     */
    data class State(
        val ok: Boolean,
        val offsetMs: Long,
        val source: String,
        val detail: String,
        val measuredAt: Long,
        val precisionMs: Long
    ) {
        fun offsetText(): String {
            val sign = if (offsetMs >= 0) "+" else "-"
            return sign + String.format(Locale.US, "%.1f", kotlin.math.abs(offsetMs) / 1000.0) + " dtk"
        }

        fun summary(): String = if (ok) {
            "jam perangkat ${offsetText()} terhadap $source (ketelitian sekitar ${precisionMs} ms)"
        } else {
            "jam perangkat tidak bisa dikoreksi ($detail)"
        }
    }

    @Volatile
    var state: State? = null
        private set

    /** Titik acuan pengukuran: jam perangkat dan jam monoton pada saat yang sama. */
    private var anchorWall = 0L
    private var anchorElapsed = 0L

    /**
     * Waktu sebenarnya sekarang.
     *
     * Bila belum pernah berhasil dikoreksi, jam perangkat dipakai apa adanya supaya
     * penjadwal tetap berjalan — tetapi Riwayat mencatat bahwa acuannya belum pasti.
     */
    fun now(): Long {
        val current = state ?: return System.currentTimeMillis()
        if (!current.ok) return System.currentTimeMillis()
        val drift = SystemClock.elapsedRealtime() - anchorElapsed
        // Perangkat baru saja reboot (jam monoton kembali ke nol) — jangan percaya acuan lama.
        if (drift < 0L || drift > 24L * 3600_000L) return System.currentTimeMillis()
        return anchorWall + drift + current.offsetMs
    }

    /** Jam perangkat tanpa koreksi, untuk ditampilkan berdampingan. */
    fun deviceNow(): Long = System.currentTimeMillis()

    /** Selisih terkoreksi (0 bila belum pernah berhasil). */
    fun offsetMs(): Long = state?.takeIf { it.ok }?.offsetMs ?: 0L

    fun format(pattern: String, locale: Locale = Locale.US): SimpleDateFormat =
        SimpleDateFormat(pattern, locale).apply { timeZone = zone }

    fun clockText(at: Long, pattern: String = "dd MMM HH:mm:ss"): String =
        format(pattern, Locale("id", "ID")).format(Date(at))

    /** Menyimpan ringkasan hasil sinkronisasi terakhir agar bisa ditampilkan di Setelan. */
    fun saveSummary(context: Context, result: State) {
        runCatching {
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString(KEY_SUMMARY, clockText(result.measuredAt) + " " + result.summary())
                .apply()
        }
    }

    fun savedSummary(context: Context): String = runCatching {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_SUMMARY, "").orEmpty()
    }.getOrDefault("")

    /**
     * Mengukur selisih jam perangkat terhadap acuan luar.
     *
     * NTP dicoba lebih dulu karena paling teliti; bila UDP 123 diblokir, header
     * `Date` dari HTTPS dipakai. Bila keduanya gagal, koreksi terakhir yang sudah
     * ada tetap dipakai dan hasilnya ditandai belum terverifikasi.
     */
    @Synchronized
    fun calibrate(reason: String): State {
        val wallStart = System.currentTimeMillis()
        val elapsedStart = SystemClock.elapsedRealtime()

        var offset: Long? = null
        var source = "-"
        var precisionMs = 0L
        // Alasan tiap kegagalan dikumpulkan: "tidak terjangkau" saja menyamarkan
        // penyebab nyata seperti izin INTERNET yang tidak ada atau DNS gagal.
        val failures = mutableListOf<String>()

        for (host in NTP_HOSTS) {
            val attempt = runCatching { ntpOffset(host) }
            val value = attempt.getOrNull()
            if (value == null) {
                failures.add("NTP $host: ${reasonOf(attempt.exceptionOrNull())}")
                continue
            }
            offset = value
            source = "NTP $host"
            precisionMs = 60L
            break
        }
        if (offset == null) {
            for (url in HTTP_URLS) {
                val host = runCatching { URL(url).host }.getOrNull() ?: url
                val attempt = runCatching { httpOffset(url) }
                val value = attempt.getOrNull()
                if (value == null) {
                    failures.add("HTTPS $host: ${reasonOf(attempt.exceptionOrNull())}")
                    continue
                }
                offset = value
                source = "HTTPS Date $host"
                precisionMs = 1_000L
                break
            }
        }

        val wallMid = (wallStart + System.currentTimeMillis()) / 2
        val elapsedMid = (elapsedStart + SystemClock.elapsedRealtime()) / 2
        val result = if (offset == null) {
            State(
                ok = false,
                offsetMs = state?.offsetMs ?: 0L,
                source = "-",
                detail = if (failures.isEmpty()) "tidak ada acuan" else failures.joinToString("; "),
                measuredAt = wallMid,
                precisionMs = 0L
            )
        } else {
            State(true, offset, source, "", wallMid, precisionMs)
        }
        if (result.ok) {
            anchorWall = wallMid
            anchorElapsed = elapsedMid
        }
        state = result
        Log.i(TAG, "sinkronisasi jam ($reason): ${result.summary()}")
        return result
    }

    /** Alasan ringkas satu kegagalan jaringan, agar penyebabnya terbaca di Riwayat. */
    private fun reasonOf(error: Throwable?): String {
        if (error == null) return "tidak diketahui"
        val text = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        return text.replace('\n', ' ').take(90)
    }

    // ------------------------------------------------------------------ NTP

    private fun ntpOffset(host: String): Long {
        val request = ByteArray(48)
        // LI = 0, versi NTP = 4, mode = 3 (client).
        request[0] = 0x23
        val socket = DatagramSocket()
        try {
            socket.soTimeout = NTP_TIMEOUT_MS
            val address = InetAddress.getByName(host)
            val sentAt = System.currentTimeMillis()
            socket.send(DatagramPacket(request, request.size, address, NTP_PORT))
            val buffer = ByteArray(48)
            socket.receive(DatagramPacket(buffer, buffer.size))
            val receivedAt = System.currentTimeMillis()
            val mode = buffer[0].toInt() and 0x07
            if (mode != 4 && mode != 3) throw IllegalStateException("balasan NTP bukan mode server ($mode)")
            val serverReceive = readTimestamp(buffer, 32)
            val serverTransmit = readTimestamp(buffer, 40)
            if (serverReceive <= 0L || serverTransmit <= 0L) throw IllegalStateException("stempel waktu kosong")
            return ((serverReceive - sentAt) + (serverTransmit - receivedAt)) / 2
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readTimestamp(buffer: ByteArray, offset: Int): Long {
        fun word(index: Int): Long =
            ((buffer[index].toLong() and 0xFF) shl 24) or
                ((buffer[index + 1].toLong() and 0xFF) shl 16) or
                ((buffer[index + 2].toLong() and 0xFF) shl 8) or
                (buffer[index + 3].toLong() and 0xFF)
        val seconds = word(offset)
        val fraction = word(offset + 4)
        return (seconds - NTP_EPOCH_DELTA) * 1000L + (fraction * 1000L) / 0x1_0000_0000L
    }

    // --------------------------------------------------------- cadangan HTTPS

    private fun httpOffset(url: String): Long {
        val sentAt = System.currentTimeMillis()
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = HTTP_TIMEOUT_MS
            readTimeout = HTTP_TIMEOUT_MS
            requestMethod = "GET"
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            connection.connect()
            val header = connection.getHeaderField("Date")
                ?: throw IllegalStateException("header Date tidak ada")
            val receivedAt = System.currentTimeMillis()
            val parsed = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("GMT") }
                .parse(header)?.time
                ?: throw IllegalStateException("header Date tidak bisa dibaca")
            // Header Date hanya menyebut detik: pakai tengah detiknya.
            return (parsed + 500L) - (sentAt + receivedAt) / 2
        } finally {
            runCatching { connection.disconnect() }
        }
    }
}
