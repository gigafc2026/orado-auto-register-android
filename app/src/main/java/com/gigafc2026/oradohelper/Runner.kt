package com.gigafc2026.oradohelper

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Menjalankan satu akun: flow login lalu flow daftar, mencatat log dan hasil.
 * Hanya satu eksekusi pada satu waktu agar ketukan tidak bertumpuk.
 */
object Runner {

    @Volatile
    var busy: Boolean = false
        private set

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun run(
        context: Context,
        account: Account,
        trigger: String,
        onFinish: ((RunEntry) -> Unit)? = null
    ) {
        val service = AutoService.instance
        if (service == null) {
            onFinish?.invoke(
                RunEntry(
                    id = Store.newId("run"),
                    accountLabel = account.label,
                    startedAt = System.currentTimeMillis(),
                    status = "error",
                    message = "Layanan aksesibilitas belum aktif",
                    lines = listOf("Aktifkan layanan aksesibilitas lebih dulu")
                )
            )
            return
        }
        if (busy) {
            onFinish?.invoke(
                RunEntry(
                    id = Store.newId("run"),
                    accountLabel = account.label,
                    startedAt = System.currentTimeMillis(),
                    status = "error",
                    message = "Masih ada eksekusi berjalan",
                    lines = listOf("Tunggu eksekusi sebelumnya selesai")
                )
            )
            return
        }

        busy = true
        val config = Store.load(context)
        val loginFlow = config.flows.firstOrNull { it.id == AppConfig.FLOW_LOGIN }
        val registerFlow = config.flows.firstOrNull { it.id == AppConfig.FLOW_REGISTER }
        val appContext = context.applicationContext

        Thread {
            val lines = mutableListOf<String>()
            val log = { message: String -> lines.add("${timeFormat.format(Date())} $message") }
            var status = "ok"
            var message = ""

            try {
                log("mulai akun \"${account.label}\" ($trigger)")
                log("aplikasi target: ${config.targetPackage}")
                if (!service.launchApp(config.targetPackage)) {
                    throw IllegalStateException("Aplikasi ${config.targetPackage} tidak bisa dibuka")
                }
                Thread.sleep(4000)

                loginFlow?.let {
                    log("flow login: ${it.name} (${it.steps.size} langkah)")
                    service.runFlow(account, it.steps, config.targetPackage, config.tapDelayMs) { line -> log(line) }
                }
                registerFlow?.let {
                    log("flow daftar: ${it.name} (${it.steps.size} langkah)")
                    service.runFlow(account, it.steps, config.targetPackage, config.tapDelayMs) { line -> log(line) }
                }
                log("selesai")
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
    }
}
