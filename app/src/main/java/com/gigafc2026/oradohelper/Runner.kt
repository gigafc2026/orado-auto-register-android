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
 *
 * Setiap eksekusi juga mengambil tangkapan layar (Android 11+) pada titik-titik
 * penting: sebelum layar dibangunkan, setelah ORADO terbuka, saat layar kunci
 * masih menutup, tiap langkah pendaftaran, dan beberapa detik setelah daftar.
 * Gambarnya disimpan di penyimpanan privat aplikasi dan bisa dibuka dari kartu
 * Riwayat, sehingga jelas di langkah mana eksekusi meleset.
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

    /** Jumlah tangkapan layar yang disimpan (sesi lama otomatis dihapus). */
    private const val KEEP_SHOTS = 10

    // Waktu selalu WIB, apa pun zona waktu perangkat.
    private val clock = TimeSync.format("HH:mm:ss.SSS")
    private val sessionFormat = TimeSync.format("yyyyMMdd-HHmmss")

    /**
     * @param targetAt epoch millis jam jadwal pendaftaran.
     * @param alreadyPrewarmed true bila aplikasi target sudah dibuka penjadwal
     *   beberapa detik sebelumnya, sehingga tidak perlu membuka lagi.
     * Langkah penutupan ORADO dan kunci layar hanya dijalankan bila seluruh
     * langkah pendaftaran selesai. Bila alur dihentikan di tengah, ORADO
     * dibiarkan terbuka supaya penyebabnya masih terlihat di layar.
     *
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
            val shots = mutableListOf<String>()
            val log: (String) -> Unit = { message ->
                lines.add("${clock.format(Date())} $message")
                Unit
            }
            val sessionId = sessionFormat.format(Date())
            val shot: (String) -> Unit = { label ->
                val path = runCatching { AutoService.instance?.captureScreen(sessionId, label) }.getOrNull()
                if (path != null) {
                    shots.add(path)
                    lines.add("${clock.format(Date())} tangkapan layar: $label")
                }
                Unit
            }
            var status = "ok"
            var message = ""

            try {
                val startedAt = TimeSync.now()
                val late = startedAt - targetAt
                log("mulai daftar akun \"${account.label}\" ($trigger)")
                log("jadwal ${clock.format(Date(targetAt))} · mulai ${clock.format(Date(startedAt))} · selisih $late ms (WIB)")
                val syncState = TimeSync.state
                log(
                    when {
                        syncState == null -> "PERINGATAN: jam belum disinkronkan — memakai jam perangkat apa adanya (WIB)"
                        syncState.ok -> "jam: ${syncState.summary()}"
                        else -> "PERINGATAN: ${syncState.summary()} — jadwal tetap WIB, ketepatan detik bisa bergeser"
                    }
                )
                // Perlindungan dari sentuhan tidak sengaja aktif sejak layar dinyalakan
                // dalam keadaan sensor atas tertutup. Menunggu sensor bebas lebih dulu
                // membuat ponsel tidak masuk kondisi itu sama sekali; bila tetap
                // tertutup, pendaftaran diteruskan tetapi sebabnya tercatat jelas.
                if (!runCatching { service.waitForProximityClear(8_000L, log) }.getOrDefault(true)) {
                    log(
                        "PERINGATAN: sensor di atas layar masih tertutup — Android bisa menampilkan "
                            + "\"ponsel Anda dilindungi dari sentuhan tidak sengaja\" dan membuang semua ketukan; "
                            + "letakkan ponsel menghadap atas dan jauhkan benda dari bagian atas layar"
                    )
                }
                log("login dilewati — sesi ORADO dianggap masih aktif")
                runCatching { service.pruneShots(KEEP_SHOTS) }

                if (late > toleranceMs) {
                    status = "late"
                    message = "Terlambat $late ms (batas $toleranceMs ms) — pendaftaran tidak dijalankan"
                    log("DILEWATI: $message")
                } else {
                    if (!alreadyPrewarmed) {
                        shot("00-sebelum-dibangunkan")
                        log("membangunkan layar lalu membuka $targetPackage")
                        if (appContext.packageManager.getLaunchIntentForPackage(targetPackage) == null) {
                            throw IllegalStateException("Aplikasi $targetPackage tidak bisa dibuka")
                        }
                        WakeActivity.launch(appContext, targetPackage)
                        // Tunggu jendela ORADO benar-benar di depan, bukan jeda tetap:
                        // setiap detik tambahan langsung menggeser jam klik.
                        var ready = runCatching {
                            service.waitForForeground(targetPackage, 4_000L)
                        }.getOrDefault(false)
                        if (!ready) {
                            log("jendela ORADO belum terlihat — membuka ulang dari layanan aksesibilitas")
                            ready = runCatching {
                                service.openTargetApp(targetPackage, 3_000L)
                            }.getOrDefault(false)
                        }
                        if (!ready) {
                            shot("01-orado-tidak-terbuka")
                            // Skenario berbasis koordinat: menjalankannya tanpa ORADO di
                            // depan berarti mengetuk aplikasi lain yang kebetulan terbuka.
                            throw IllegalStateException(
                                "ORADO tidak terbuka di depan layar — ketukan dibatalkan agar tidak mengenai aplikasi lain"
                            )
                        }
                        log("jendela ORADO siap")
                        Thread.sleep(400L)
                        shot("01-orado-terbuka")
                    }

                    val keyguard = appContext.getSystemService(KeyguardManager::class.java)
                    if (keyguard?.isKeyguardLocked == true) {
                        // Beri kesempatan WakeActivity menyelesaikan pengetikan PIN.
                        // Sejak versi 1.9 layar dikunci aplikasi sendiri setelah
                        // pendaftaran, jadi perangkat biasanya masih tidur saat jadwal
                        // tiba dan display butuh beberapa detik untuk siap.
                        var waited = 0L
                        while (keyguard.isKeyguardLocked && waited < 6_000L) {
                            Thread.sleep(250L)
                            waited += 250L
                        }
                        if (keyguard.isKeyguardLocked) {
                            log("PERINGATAN: perangkat masih terkunci setelah menunggu $waited ms — buka PIN dicoba lagi sekarang")
                            shot("02-kunci-masih-tertutup")
                            retryUnlock(service, config, log, shot)
                        }
                        if (!keyguard.isKeyguardLocked) log("layar berhasil dibuka")
                    }

                    if (keyguard?.isKeyguardLocked == true) {
                        // Klik tidak akan sampai ke ORADO selama keyguard menutupi layar;
                        // lebih baik dilaporkan jelas daripada tercatat "berhasil".
                        status = "error"
                        message = "Layar tetap terkunci — PIN tidak terbuka"
                        log("DILEWATI: $message")
                        shot("03-gagal-terkunci")
                    } else {
                        // Sebelum ketukan pertama, pastikan lagi ORADO yang di depan.
                        // Bisa saja jendelanya tidak pernah tampil walau pembukaan
                        // dilaporkan berhasil (perangkat masih terkunci, atau sentuhan
                        // ditahan sistem saat layar baru bangun).
                        val targetInFront = runCatching {
                            service.openTargetApp(targetPackage, 3_000L)
                        }.getOrDefault(false)
                        shot(if (targetInFront) "05-orado-siap" else "05-orado-tidak-di-depan")
                        // Pemeriksaan terakhir sebelum ketukan pertama: layar baru saja
                        // menyala, dan justru saat itulah Android paling sering menahan
                        // sentuhan bila ada yang menutupi bagian atas ponsel.
                        if (targetInFront && !runCatching { service.waitForProximityClear(6_000L, log) }.getOrDefault(true)) {
                            log("PERINGATAN: sensor di atas layar tertutup lagi — ketukan pertama bisa dibuang sistem")
                        }
                        val lateAfterSettle = TimeSync.now() - targetAt
                        if (!targetInFront) {
                            status = "error"
                            message = "ORADO tidak berada di depan layar — ketukan dibatalkan agar tidak mengenai aplikasi lain"
                            log("DIBATALKAN: $message")
                        } else if (lateAfterSettle > toleranceMs) {
                            status = "late"
                            message = "Terlambat $lateAfterSettle ms sebelum klik pertama (batas $toleranceMs ms) — tidak ada klik dikirim"
                            log("DILEWATI: $message")
                        } else {
                            log("skenario daftar: ${steps.size} langkah")
                            val completed = runCatching {
                                service.runFlow(account, steps, targetPackage, tapDelayMs, { line -> log(line) }, shot)
                            }.getOrDefault(false)
                            log("selesai ${clock.format(Date(TimeSync.now()))} (${TimeSync.now() - targetAt} ms setelah jadwal)")
                            if (completed) {
                                shot("20-setelah-langkah-terakhir")

                                // Beri waktu server ORADO mencatat pendaftaran, lalu rapikan
                                // perangkat: ORADO ditutup dan layar dikunci lagi.
                                log("menunggu ${POST_REGISTER_WAIT_MS / 1000} detik sebelum menutup ORADO")
                                Thread.sleep(POST_REGISTER_WAIT_MS)
                                shot("21-hasil-pendaftaran")

                                val close = runCatching { service.closeApp(targetPackage) }.getOrNull()
                                log(close?.detail ?: "penutupan ORADO tidak bisa dijalankan (layanan aksesibilitas berhenti)")

                                val locked = runCatching { service.lockScreen() }.getOrDefault(false)
                                log(
                                    if (locked) "layar dikunci kembali"
                                    else "kunci layar otomatis butuh Android 9+ — layar akan mati sesuai timeout"
                                )
                            } else {
                                status = "error"
                                message = "Langkah pendaftaran dihentikan karena layar berpindah ke aplikasi lain"
                                log("DIHENTIKAN: $message")
                                // Jangan ditutup: pendaftaran belum selesai. Menutup ORADO
                                // di sini membuat aplikasi seolah-olah "keluar sendiri" di
                                // tengah pendaftaran, dan penyebabnya ikut hilang dari layar.
                                log("ORADO dibiarkan terbuka dan layar tidak dikunci — selesaikan manual sekali, lalu lihat tangkapan layar langkah terakhir")
                            }
                        }
                    }
                }
            } catch (err: Exception) {
                status = "error"
                message = err.message ?: "gagal"
                log("GAGAL: $message")
                runCatching { shot("99-gagal") }
            } finally {
                busy = false
            }

            val entry = RunEntry(
                id = Store.newId("run"),
                accountLabel = account.label,
                startedAt = TimeSync.now(),
                status = status,
                message = message,
                lines = lines,
                shots = shots.toList()
            )
            Store.addRun(appContext, entry)
            onFinish?.invoke(entry)
        }.start()
        return true
    }

    /**
     * Percobaan buka PIN pada saat jadwal, ketika upaya saat prewarm (1 menit
     * lebih awal) gagal — umumnya karena layar kunci sedang menampilkan panel
     * media (Spotify dan sejenisnya) sehingga bantalan PIN tidak pernah muncul.
     */
    private fun retryUnlock(
        service: AutoService,
        config: AppConfig,
        log: (String) -> Unit,
        shot: (String) -> Unit
    ): Boolean {
        if (!config.pinUnlockEnabled) return false
        val pin = config.lockPin.filter { it.isDigit() }
        if (pin.isEmpty()) return false

        for (round in 1..2) {
            val result = runCatching { service.enterKeyguardPin(pin) }.getOrNull()
            log("buka PIN percobaan $round: ${if (result?.unlocked == true) "berhasil" else "gagal"} — ${result?.detail ?: "layanan aksesibilitas tidak aktif"}")
            if (result?.unlocked == true) return true
            // PIN ditolak: mengulang hanya menambah risiko jeda percobaan/penguncian.
            if (result?.detail?.contains("ditolak") == true) return false
            shot("04-buka-pin-gagal-$round")
            Thread.sleep(700L)
        }
        return false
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
            startedAt = TimeSync.now(),
            status = status,
            message = message,
            lines = lines
        )
        runCatching { Store.addRun(context, entry) }
        onFinish?.invoke(entry)
    }
}
