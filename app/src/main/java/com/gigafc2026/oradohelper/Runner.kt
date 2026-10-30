package com.gigafc2026.oradohelper

import android.app.KeyguardManager
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Menjalankan flow "Daftar turnamen" sekali untuk satu akun.
 *
 * Login tidak lagi diotomasi: sesi ORADO tetap tersimpan setelah pengguna
 * pernah login sendiri, jadi yang perlu diklik saat jadwal tiba hanyalah
 * langkah pendaftaran turnamen.
 *
 * Aturan waktu: penjadwal memanggil [register] tepat pada jam jadwal. Bila
 * selisih terhadap jadwal sudah melewati `toleranceMs`, tidak ada ketukan yang
 * dikirim dan hasilnya dicatat berstatus "late" agar terlihat di riwayat.
 */
object Runner {

    @Volatile
    var busy: Boolean = false
        private set

    /**
     * Jeda setelah pendaftaran sebelum ORADO ditutup. Pendaftaran perlu waktu
     * untuk terekam di server ORADO; menutup aplikasi terlalu cepat bisa membuat
     * permintaan ikut terputus.
     */
    private const val POST_REGISTER_WAIT_MS = 15_000L

    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    /**
     * @param targetAt epoch millis jam jadwal pendaftaran.
     * @param alreadyPrewarmed true bila aplikasi target sudah dibuka penjadwal
     *   beberapa detik sebelumnya, sehingga tidak perlu membuka lagi.
     * @return true bila permintaan diterima (flow mulai berjalan atau hasilnya
     *   sudah dicatat); false bila masih ada eksekusi lain atau layanan mati,
     *   sehingga pemanggil bisa mencoba lagi di putaran berikutnya.
     */
    fun register(
        context: Context,
        account: Account,
        targetAt: Long,
        toleranceMs: Long,
        trigger: String,
        alreadyPrewarmed: Boolean,
        onFinish: ((RunEntry) -> Unit)? = null
    ): Boolean {
        val appContext = context.applicationContext
        val service = AutoService.instance
        if (service == null) {
            report(
                appContext,
                account,
                "error",
                "Layanan aksesibilitas belum aktif",
                listOf("Aktifkan layanan aksesibilitas lebih dulu"),
                onFinish
            )
            return false
        }
        if (busy) return false

        val config = Store.load(appContext)
        val steps = config.flows.firstOrNull { it.id == AppConfig.FLOW_REGISTER }?.steps?.toList().orEmpty()
        val targetPackage = config.targetPackage
        val tapDelayMs = config.tapDelayMs

        if (steps.isEmpty()) {
            report(
                appContext,
                account,
                "error",
                "Skenario \"Daftar turnamen\" belum direkam",
                listOf("Rekam langkah pendaftaran lebih dulu di kartu Skenario"),
                onFinish
            )
            return true
        }

        busy = true
        Thread {
            val lines = mutableListOf<String>()
            val log = { message: String -> lines.add("${clock.format(Date())} $message") }
            var status = "ok"
            var message = ""

            try {
                val startedAt = System.currentTimeMillis()
                val late = startedAt - targetAt
                log("mulai daftar akun \"${account.label}\" ($trigger)")
                log("jadwal ${clock.format(Date(targetAt))} · mulai ${clock.format(Date(startedAt))} · selisih $late ms")
                log("login dilewati — sesi ORADO dianggap masih aktif")

                if (late > toleranceMs) {
                    status = "late"
                    message = "Terlambat $late ms (batas $toleranceMs ms) — pendaftaran tidak dijalankan"
                    log("DILEWATI: $message")
                } else {
                    if (!alreadyPrewarmed) {
                        log("membangunkan layar lalu membuka $targetPackage")
                        if (appContext.packageManager.getLaunchIntentForPackage(targetPackage) == null) {
                            throw IllegalStateException("Aplikasi $targetPackage tidak bisa dibuka")
                        }
                        WakeActivity.launch(appContext, targetPackage)
                        // Tunggu jendela ORADO benar-benar di depan, bukan jeda tetap:
                        // setiap detik tambahan langsung menggeser jam klik.
                        val ready = runCatching {
                            service.waitForForeground(targetPackage, 4_000L)
                        }.getOrDefault(false)
                        log(if (ready) "jendela ORADO siap" else "jendela ORADO belum terdeteksi — lanjut dengan jeda pendek")
                        Thread.sleep(if (ready) 400L else 1_200L)
                    }

                    val keyguard = appContext.getSystemService(KeyguardManager::class.java)
                    if (keyguard?.isKeyguardLocked == true && config.pinUnlockEnabled) {
                        // Beri kesempatan WakeActivity menyelesaikan pengetikan PIN.
                        // Sejak versi 1.9 layar dikunci aplikasi sendiri setelah
                        // pendaftaran, jadi perangkat biasanya masih tidur saat jadwal
                        // tiba dan display butuh beberapa detik untuk siap.
                        for (attempt in 0 until 24) {
                            if (!keyguard.isKeyguardLocked) break
                            Thread.sleep(250L)
                        }
                    }
                    if (keyguard?.isKeyguardLocked == true) {
                        val detail = if (keyguard.isDeviceLocked) {
                            " dengan PIN/pola/sidik jari — ketukan tidak akan sampai ke ORADO"
                        } else {
                            " — coba buka kuncinya"
                        }
                        log("PERINGATAN: perangkat masih terkunci$detail")
                    }

                    val lateAfterSettle = System.currentTimeMillis() - targetAt
                    if (lateAfterSettle > toleranceMs) {
                        status = "late"
                        message = "Terlambat $lateAfterSettle ms sebelum klik pertama (batas $toleranceMs ms) — tidak ada klik dikirim"
                        log("DILEWATI: $message")
                    } else {
                        log("skenario daftar: ${steps.size} langkah")
                        service.runFlow(account, steps, targetPackage, tapDelayMs) { line -> log(line) }
                        log("selesai ${clock.format(Date())} (${System.currentTimeMillis() - targetAt} ms setelah jadwal)")

                        // Beri waktu server ORADO mencatat pendaftaran, lalu rapikan
                        // perangkat: ORADO ditutup dan layar dikunci lagi.
                        log("menunggu ${POST_REGISTER_WAIT_MS / 1000} detik sebelum menutup ORADO")
                        Thread.sleep(POST_REGISTER_WAIT_MS)

                        val close = runCatching { service.closeApp(targetPackage) }.getOrNull()
                        log(close?.detail ?: "penutupan ORADO tidak bisa dijalankan (layanan aksesibilitas berhenti)")

                        val locked = runCatching { service.lockScreen() }.getOrDefault(false)
                        log(
                            if (locked) "layar dikunci kembali"
                            else "kunci layar otomatis butuh Android 9+ — layar akan mati sesuai timeout"
                        )
                    }
                }
            } catch (err: Exception) {
                status = "error"
                message = err.message ?: "gagal"
                log("GAGAL: $message")
            } finally {
                busy = false
            }

            val entry = RunEntry(
                id = Store.newId("run"),
                accountLabel = account.label,
                startedAt = System.currentTimeMillis(),
                status = status,
                message = message,
                lines = lines
            )
            Store.addRun(appContext, entry)
            onFinish?.invoke(entry)
        }.start()
        return true
    }

    private fun report(
        context: Context,
        account: Account,
        status: String,
        message: String,
        lines: List<String>,
        onFinish: ((RunEntry) -> Unit)?
    ) {
        val entry = RunEntry(
            id = Store.newId("run"),
            accountLabel = account.label,
            startedAt = System.currentTimeMillis(),
            status = status,
            message = message,
            lines = lines
        )
        runCatching { Store.addRun(context, entry) }
        onFinish?.invoke(entry)
    }
}
