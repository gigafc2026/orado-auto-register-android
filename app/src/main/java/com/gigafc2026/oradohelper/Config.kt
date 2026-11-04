package com.gigafc2026.oradohelper

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Account(
    val id: String,
    var label: String,
    var username: String,
    var password: String,
    var enabled: Boolean = true
)

data class Step(
    var type: String,
    var x: Double? = null,
    var y: Double? = null,
    var x2: Double? = null,
    var y2: Double? = null,
    var text: String? = null,
    var ms: Long? = null,
    var key: String? = null,
    var afterMs: Long? = null
) {
    fun describe(): String = when (type) {
        "tap" -> "klik (${fmt(x)}, ${fmt(y)})"
        "swipe" -> "geser (${fmt(x)}, ${fmt(y)}) → (${fmt(x2)}, ${fmt(y2)})"
        "type" -> "ketik \"${(text ?: "").take(24)}\""
        "key" -> "tekan ${key ?: "Enter"}"
        "wait" -> "tunggu ${ms ?: 1000} ms"
        "launch" -> "buka aplikasi Orado"
        "back" -> "tombol kembali"
        "home" -> "tombol home"
        else -> type
    }

    private fun fmt(v: Double?) = v?.let { String.format("%.3f", it) } ?: "-"
}

class AppConfig {
    var targetPackage: String = "id.co.orado"
    var tapDelayMs: Long = 400

    /**
     * Batas keterlambatan pendaftaran dalam detik. Klik tetap dikirim selama
     * selisih terhadap jadwal belum melewati nilai ini; lebih dari itu pendaftaran
     * dilewati dan dicatat "terlambat".
     *
     * Bawaan 1 menit: membangunkan layar dari kondisi tidur, membuka kunci PIN, dan
     * memuat ORADO bisa memakan beberapa detik, sehingga batas 2 detik hampir selalu
     * berakhir "terlambat" walau pendaftaran sebenarnya masih bisa dikirim.
     */
    var registerToleranceSeconds: Int = 60

    /**
     * Berapa detik sebelum jam jadwal jam dikoreksi ulang lewat NTP/HTTPS.
     * Bawaan 300 detik (5 menit): cukup awal untuk ponsel yang baru dibangunkan
     * dari tidur, tanpa menunggu sampai ketukan pertama harus dikirim.
     */
    var syncLeadSeconds: Int = 300

    /**
     * Opsi eksperimental: ketik PIN kunci layar lewat aksesibilitas sebelum ORADO
     * dibuka. Android tidak menyediakan API resmi untuk membuka kunci aman, jadi
     * ini bergantung pada keypad PIN bawaan sistem yang terekspos ke aksesibilitas.
     */
    var pinUnlockEnabled: Boolean = false

    /** PIN kunci layar perangkat. Disimpan apa adanya di penyimpanan privat aplikasi. */
    var lockPin: String = ""

    /** Hasil percobaan buka-kunci terakhir, ditampilkan di kartu Setelan. */
    var pinLastResult: String = ""

    val accounts: MutableList<Account> = mutableListOf()

    /**
     * Hanya satu skenario: pendaftaran turnamen. Login tidak diotomasi karena
     * sesi ORADO tetap tersimpan setelah pengguna pernah login sendiri.
     */
    val flows: MutableList<Flow> = mutableListOf(Flow(FLOW_REGISTER, "Daftar turnamen"))

    val schedules: MutableList<Schedule> = mutableListOf()
    val runs: MutableList<RunEntry> = mutableListOf()

    companion object {
        const val FLOW_REGISTER = "flow_register"

        /** Naikkan bila semantik penyimpanan berubah; dipakai untuk migrasi nilai lama. */
        const val CONFIG_VERSION = 3
    }
}

class Flow(val id: String, var name: String, val steps: MutableList<Step> = mutableListOf())

class Schedule(
    val id: String,
    var label: String,
    var accountId: String,
    var enabled: Boolean = true,
    var hour: Int = 19,
    var minute: Int = 55,
    var second: Int = 0,
    var days: MutableList<Int> = mutableListOf(0, 1, 2, 3, 4, 5, 6),
    var registerFlowId: String = AppConfig.FLOW_REGISTER,
    var lastSlotKey: String? = null
) {
    fun timeText(): String = String.format("%02d:%02d:%02d", hour, minute, second)

    fun daysText(): String {
        if (days.isEmpty() || days.size == 7) return "setiap hari"
        val names = listOf("Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab")
        return days.sorted().joinToString(", ") { names.getOrElse(it) { "?" } }
    }
}

data class RunEntry(
    val id: String,
    val accountLabel: String,
    val startedAt: Long,
    val status: String,
    val message: String,
    val lines: List<String>,
    /** Path relatif tangkapan layar (mis. `shots/20260101-195500/10-langkah-01-tap.jpg`). */
    val shots: List<String> = emptyList()
)

object Store {
    private const val FILE_NAME = "config.json"

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    fun load(context: Context): AppConfig {
        val target = file(context)
        if (!target.exists()) {
            val fresh = AppConfig()
            save(context, fresh)
            return fresh
        }
        return runCatching { parse(JSONObject(target.readText())) }.getOrElse { AppConfig() }
    }

    fun save(context: Context, config: AppConfig) {
        file(context).writeText(toJson(config).toString(2))
    }

    fun addRun(context: Context, entry: RunEntry) {
        val config = load(context)
        config.runs.add(0, entry)
        while (config.runs.size > 50) {
            config.runs.removeAt(config.runs.size - 1)
        }
        save(context, config)
    }

    /** Mengganti daftar tangkapan layar satu eksekusi (dipakai saat foto dihapus). */
    fun updateRunShots(context: Context, runId: String, shots: List<String>) {
        val config = load(context)
        val index = config.runs.indexOfFirst { it.id == runId }
        if (index < 0) return
        config.runs[index] = config.runs[index].copy(shots = shots)
        save(context, config)
    }

    fun newId(prefix: String) = "${prefix}_${UUID.randomUUID().toString().take(8)}"

    // ---------- JSON ----------

    private fun toJson(config: AppConfig): JSONObject = JSONObject().apply {
        put("targetPackage", config.targetPackage)
        put("tapDelayMs", config.tapDelayMs)
        put("configVersion", AppConfig.CONFIG_VERSION)
        put("registerToleranceSeconds", config.registerToleranceSeconds)
        put("syncLeadSeconds", config.syncLeadSeconds)
        put("pinUnlockEnabled", config.pinUnlockEnabled)
        put("lockPin", config.lockPin)
        put("pinLastResult", config.pinLastResult)
        put("accounts", JSONArray().apply { config.accounts.forEach { put(accountJson(it)) } })
        put("flows", JSONArray().apply { config.flows.forEach { put(flowJson(it)) } })
        put("schedules", JSONArray().apply { config.schedules.forEach { put(scheduleJson(it)) } })
        put("runs", JSONArray().apply { config.runs.forEach { put(runJson(it)) } })
    }

    private fun accountJson(account: Account) = JSONObject().apply {
        put("id", account.id)
        put("label", account.label)
        put("username", account.username)
        put("password", account.password)
        put("enabled", account.enabled)
    }

    private fun stepJson(step: Step) = JSONObject().apply {
        put("type", step.type)
        step.x?.let { put("x", it) }
        step.y?.let { put("y", it) }
        step.x2?.let { put("x2", it) }
        step.y2?.let { put("y2", it) }
        step.text?.let { put("text", it) }
        step.ms?.let { put("ms", it) }
        step.key?.let { put("key", it) }
        step.afterMs?.let { put("afterMs", it) }
    }

    private fun flowJson(flow: Flow) = JSONObject().apply {
        put("id", flow.id)
        put("name", flow.name)
        put("steps", JSONArray().apply { flow.steps.forEach { put(stepJson(it)) } })
    }

    private fun scheduleJson(schedule: Schedule) = JSONObject().apply {
        put("id", schedule.id)
        put("label", schedule.label)
        put("accountId", schedule.accountId)
        put("enabled", schedule.enabled)
        put("hour", schedule.hour)
        put("minute", schedule.minute)
        put("second", schedule.second)
        put("days", JSONArray(schedule.days))
        put("registerFlowId", schedule.registerFlowId)
        schedule.lastSlotKey?.let { put("lastSlotKey", it) }
    }

    private fun runJson(run: RunEntry) = JSONObject().apply {
        put("id", run.id)
        put("accountLabel", run.accountLabel)
        put("startedAt", run.startedAt)
        put("status", run.status)
        put("message", run.message)
        put("lines", JSONArray(run.lines))
        put("shots", JSONArray(run.shots))
    }

    private fun parse(json: JSONObject): AppConfig {
        val config = AppConfig()
        config.targetPackage = json.optString("targetPackage", "id.co.orado")
        config.tapDelayMs = json.optLong("tapDelayMs", 400)
        // Berkas lama menyimpan toleransi 2 detik yang hampir selalu berakhir
        // "terlambat" karena buka kunci + memuat ORADO butuh beberapa detik.
        // Mulai 1.13 bawaannya 1 menit; nilai lama sengaja tidak dipercaya.
        val configVersion = json.optInt("configVersion", 0)
        config.registerToleranceSeconds =
            if (configVersion >= AppConfig.CONFIG_VERSION) {
                json.optInt("registerToleranceSeconds", 60)
            } else {
                60
            }
        config.syncLeadSeconds = json.optInt("syncLeadSeconds", 300).coerceIn(10, 3600)
        config.pinUnlockEnabled = json.optBoolean("pinUnlockEnabled", false)
        config.lockPin = json.optString("lockPin", "").filter { it.isDigit() }
        config.pinLastResult = json.optString("pinLastResult", "")

        val accounts = json.optJSONArray("accounts") ?: JSONArray()
        for (i in 0 until accounts.length()) {
            val o = accounts.getJSONObject(i)
            config.accounts.add(
                Account(
                    id = o.optString("id"),
                    label = o.optString("label"),
                    username = o.optString("username"),
                    password = o.optString("password"),
                    enabled = o.optBoolean("enabled", true)
                )
            )
        }

        // Hanya flow "Daftar turnamen" yang dipakai. Langkah login dari versi
        // sebelumnya sengaja dibuang agar tidak ikut dijalankan.
        val flows = json.optJSONArray("flows") ?: JSONArray()
        val registerSteps = mutableListOf<Step>()
        for (i in 0 until flows.length()) {
            val o = flows.getJSONObject(i)
            if (o.optString("id") != AppConfig.FLOW_REGISTER) continue
            val steps = o.optJSONArray("steps") ?: JSONArray()
            for (j in 0 until steps.length()) {
                val s = steps.getJSONObject(j)
                registerSteps.add(
                    Step(
                        type = s.optString("type"),
                        x = if (s.has("x")) s.optDouble("x") else null,
                        y = if (s.has("y")) s.optDouble("y") else null,
                        x2 = if (s.has("x2")) s.optDouble("x2") else null,
                        y2 = if (s.has("y2")) s.optDouble("y2") else null,
                        text = if (s.has("text")) s.optString("text") else null,
                        ms = if (s.has("ms")) s.optLong("ms") else null,
                        key = if (s.has("key")) s.optString("key") else null,
                        afterMs = if (s.has("afterMs")) s.optLong("afterMs") else null
                    )
                )
            }
        }
        config.flows.clear()
        config.flows.add(Flow(AppConfig.FLOW_REGISTER, "Daftar turnamen", registerSteps))

        val schedules = json.optJSONArray("schedules") ?: JSONArray()
        for (i in 0 until schedules.length()) {
            val o = schedules.getJSONObject(i)
            val days = mutableListOf<Int>()
            o.optJSONArray("days")?.let { arr ->
                for (k in 0 until arr.length()) days.add(arr.getInt(k))
            }
            config.schedules.add(
                Schedule(
                    id = o.optString("id"),
                    label = o.optString("label"),
                    accountId = o.optString("accountId"),
                    enabled = o.optBoolean("enabled", true),
                    hour = o.optInt("hour", 19),
                    minute = o.optInt("minute", 55),
                    second = o.optInt("second", 0).coerceIn(0, 59),
                    days = if (days.isEmpty()) mutableListOf(0, 1, 2, 3, 4, 5, 6) else days,
                    registerFlowId = AppConfig.FLOW_REGISTER,
                    lastSlotKey = if (o.has("lastSlotKey")) o.optString("lastSlotKey") else null
                )
            )
        }

        val runs = json.optJSONArray("runs") ?: JSONArray()
        for (i in 0 until runs.length()) {
            val o = runs.getJSONObject(i)
            val lines = mutableListOf<String>()
            o.optJSONArray("lines")?.let { arr ->
                for (k in 0 until arr.length()) lines.add(arr.getString(k))
            }
            val shots = mutableListOf<String>()
            o.optJSONArray("shots")?.let { arr ->
                for (k in 0 until arr.length()) shots.add(arr.getString(k))
            }
            config.runs.add(
                RunEntry(
                    id = o.optString("id"),
                    accountLabel = o.optString("accountLabel"),
                    startedAt = o.optLong("startedAt"),
                    status = o.optString("status"),
                    message = o.optString("message"),
                    shots = shots,
                    lines = lines
                )
            )
        }

        return config
    }
}
