package com.gigafc2026.oradohelper

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var config: AppConfig
    private lateinit var container: LinearLayout

    private val bg = Color.parseColor("#0B1020")
    private val cardBg = Color.parseColor("#151C2E")
    private val line = Color.parseColor("#27324B")
    private val textColor = Color.parseColor("#E6EBF5")
    private val muted = Color.parseColor("#93A1BB")
    private val accent = Color.parseColor("#3B82F6")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(18), dp(14), dp(40))
            setBackgroundColor(bg)
        }
        setContentView(ScrollView(this).apply {
            addView(container)
            setBackgroundColor(bg)
        })
    }

    override fun onResume() {
        super.onResume()
        config = Store.load(this)
        render()
    }

    // ---------------------------------------------------------------- render

    private fun render() {
        container.removeAllViews()
        container.addView(header())
        container.addView(accessibilityCard())
        container.addView(schedulerCard())
        container.addView(accountsCard())
        container.addView(flowsCard())
        container.addView(schedulesCard())
        container.addView(runsCard())
        container.addView(settingsCard())
    }

    private fun header(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@MainActivity).apply {
            text = "Orado Metro"
            setTextColor(textColor)
            textSize = 21f
        })
        addView(TextView(this@MainActivity).apply {
            text = "Pendaftaran turnamen otomatis di aplikasi ORADO"
            setTextColor(muted)
            textSize = 12f
        })
        setPadding(0, 0, 0, dp(12))
    }

    private fun accessibilityCard(): View {
        val enabled = AutoService.isEnabled(this)
        return card("Layanan aksesibilitas").apply {
            addView(small(if (enabled) "Aktif — siap menjalankan skenario" else "Belum aktif — wajib diaktifkan", !enabled))
            val row = horizontal()
            row.addView(action("Buka Setelan") { AutoService.openAccessibilitySettings(this@MainActivity) })
            row.addView(ghost("Buka ORADO") {
                if (packageManager.getLaunchIntentForPackage(config.targetPackage) == null) {
                    toast("Aplikasi ${config.targetPackage} tidak ditemukan")
                } else {
                    // Lewat WakeActivity agar layar ikut dinyalakan bila sedang mati/terkunci.
                    WakeActivity.launch(this@MainActivity, config.targetPackage)
                }
            })
            addView(row)
        }
    }

    private fun schedulerCard(): View {
        val active = SchedulerService.running
        val inWindow = ActiveHours.isActive(TimeSync.now())
        return card("Penjadwal").apply {
            addView(small(if (active) "Berjalan — memantau jadwal tiap detik" else "Berhenti", !active))
            addView(
                small(
                    if (inWindow) {
                        "Jam aktif ${ActiveHours.windowText()} — penjadwal bangun dan jadwal diklik tepat waktu."
                    } else {
                        "Di luar jam aktif — mode tidur otomatis: wakelock dilepas dan pemeriksaan " +
                            "jadwal berhenti sampai ${ActiveHours.nextStartText(TimeSync.now())}."
                    },
                    !inWindow
                )
            )
            addView(small("Login tidak dijalankan: sesi ORADO dianggap masih aktif. Pendaftaran diklik tepat pada jam jadwal, toleransi ${config.registerToleranceSeconds} detik — setelah itu dilewati. Setelah daftar, ORADO ditutup 15 detik kemudian lewat Recent Apps → \"Hapus semua\", lalu layar dikunci kembali."))
            val row = horizontal()
            if (active) {
                row.addView(ghost("Hentikan") {
                    SchedulerService.stop(this@MainActivity)
                    toast("Penjadwal dihentikan")
                    render()
                })
            } else {
                row.addView(action("Mulai penjadwal") {
                    if (!AutoService.isEnabled(this@MainActivity)) {
                        toast("Aktifkan layanan aksesibilitas dulu")
                    } else {
                        SchedulerService.start(this@MainActivity)
                        toast("Penjadwal berjalan")
                        render()
                    }
                })
            }
            addView(row)
        }
    }

    private fun accountsCard(): View = card("Akun (${config.accounts.size})").apply {
        if (config.accounts.isEmpty()) {
            addView(small("Belum ada akun. Tambahkan akun ORADO yang Anda miliki."))
        }
        config.accounts.forEach { account ->
            val row = horizontal()
            row.addView(TextView(this@MainActivity).apply {
                text = "${account.label}\n${account.username}"
                setTextColor(textColor)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(ghost("Hapus") {
                config.accounts.removeAll { it.id == account.id }
                config.schedules.removeAll { it.accountId == account.id }
                Store.save(this@MainActivity, config)
                render()
            })
            addView(row)
        }
        addView(action("+ Tambah akun") { accountDialog() })
    }

    private fun flowsCard(): View = card("Skenario").apply {
        addView(small("Rekam hanya langkah pendaftaran turnamen. Login tidak perlu direkam karena sesi ORADO tetap aktif. Klik direkam sebagai posisi layar 0–1, jadi tetap proporsional."))
        config.flows.forEach { flow ->
            val row = horizontal()
            row.addView(TextView(this@MainActivity).apply {
                text = "${flow.name}\n${flow.steps.size} langkah"
                setTextColor(textColor)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(ghost("Rekam") { startRecording(flow) })
            row.addView(ghost("Lihat") { showSteps(flow) })
            if (flow.steps.isNotEmpty()) {
                row.addView(ghost("Kosongkan") {
                    flow.steps.clear()
                    Store.save(this@MainActivity, config)
                    render()
                })
            }
            addView(row)
        }
    }

    private fun schedulesCard(): View = card("Jadwal (${config.schedules.size})").apply {
        if (config.schedules.isEmpty()) {
            addView(small("Belum ada jadwal. Satu jadwal terikat ke satu akun."))
        }
        config.schedules.forEach { schedule ->
            val account = config.accounts.firstOrNull { it.id == schedule.accountId }
            val row = horizontal()
            row.addView(TextView(this@MainActivity).apply {
                text = "${schedule.label}\n${account?.label ?: "(akun dihapus)"} · ${schedule.timeText()} · ${schedule.daysText()}"
                setTextColor(textColor)
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(CheckBox(this@MainActivity).apply {
                isChecked = schedule.enabled
                setOnCheckedChangeListener { _, checked ->
                    schedule.enabled = checked
                    Store.save(this@MainActivity, config)
                }
            })
            row.addView(ghost("Jalankan") {
                if (account == null) {
                    toast("Akun untuk jadwal ini sudah dihapus")
                } else {
                    runAccount(account, "manual")
                }
            })
            row.addView(ghost("Hapus") {
                config.schedules.removeAll { it.id == schedule.id }
                Store.save(this@MainActivity, config)
                render()
            })
            addView(row)
        }
        addView(action("+ Tambah jadwal") { scheduleDialog() })
    }

    private fun runsCard(): View = card("Riwayat").apply {
        if (config.runs.isEmpty()) {
            addView(small("Belum ada eksekusi."))
        }
        config.runs.take(6).forEach { run ->
            val row = horizontal()
            row.addView(TextView(this@MainActivity).apply {
                val time = TimeSync.format("dd MMM HH:mm", Locale("id", "ID")).format(Date(run.startedAt))
                text = "$time · ${run.accountLabel}\n" + (when (run.status) {
                    "ok" -> "berhasil"
                    "late" -> run.message
                    else -> "gagal: ${run.message}"
                })
                setTextColor(
                    when (run.status) {
                        "ok" -> Color.parseColor("#86EFAC")
                        "late" -> Color.parseColor("#FDE68A")
                        else -> Color.parseColor("#FCA5A5")
                    }
                )
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (run.shots.isNotEmpty()) {
                row.addView(ghost("Foto ${run.shots.size}") { shotsDialog(run) })
            }
            row.addView(ghost("Log") {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Log ${run.accountLabel}")
                    .setMessage(run.lines.joinToString("\n"))
                    .setPositiveButton("Tutup", null)
                    .show()
            })
            addView(row)
        }
        if (config.runs.any { it.shots.isNotEmpty() }) {
            addView(ghost("Hapus semua foto") { confirmDeleteAllShots() })
        }
    }

    private fun settingsCard(): View = card("Setelan").apply {
        addView(small("Aplikasi target: ${config.targetPackage} · jeda antar langkah ${config.tapDelayMs} ms · toleransi daftar ${config.registerToleranceSeconds} detik"))
        addView(small(pinSummary()))
        addView(small(timeSummary()))
        addView(ghost("Sinkronkan jam sekarang") {
            toast("Mengukur selisih jam...")
            Thread({
                val result = TimeSync.calibrate("manual")
                runCatching { TimeSync.saveSummary(this@MainActivity, result) }
                runOnUiThread {
                    toast(result.summary())
                    render()
                }
            }, "orado-sync-manual").start()
        })
        addView(ghost("Ubah setelan") {
            val layout = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(0))
            }
            val packageInput = EditText(this@MainActivity).apply {
                setText(config.targetPackage)
                hint = "id.co.orado"
                setTextColor(textColor)
            }
            val delayInput = EditText(this@MainActivity).apply {
                setText(config.tapDelayMs.toString())
                hint = "400"
                inputType = InputType.TYPE_CLASS_NUMBER
                setTextColor(textColor)
            }
            layout.addView(label("Paket aplikasi target"))
            layout.addView(packageInput)
            layout.addView(label("Jeda antar langkah (ms)"))
            layout.addView(delayInput)

            val syncInput = EditText(this@MainActivity).apply {
                setText(config.syncLeadSeconds.toString())
                hint = "300"
                inputType = InputType.TYPE_CLASS_NUMBER
                setTextColor(textColor)
            }
            layout.addView(label("Sinkronisasi jam: berapa detik sebelum jadwal"))
            layout.addView(syncInput)
            layout.addView(small("Bawaan 300 detik (5 menit). Jam dikoreksi dari time.google.com / pool.ntp.org; bila UDP 123 diblokir operator, dipakai header Date lewat HTTPS. Semua jadwal memakai WIB (GMT+7). Isi 10 sampai 3600."))

            val pinSwitch = android.widget.CheckBox(this@MainActivity).apply {
                text = "Buka kunci PIN otomatis (eksperimental)"
                isChecked = config.pinUnlockEnabled
                setTextColor(textColor)
            }
            val pinInput = EditText(this@MainActivity).apply {
                setText(config.lockPin)
                hint = "PIN kunci layar"
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
                setTextColor(textColor)
            }
            layout.addView(pinSwitch)
            layout.addView(label("PIN kunci layar perangkat"))
            layout.addView(pinInput)
            layout.addView(small("Android tidak menyediakan cara resmi membuka kunci aman. Opsi ini menekan keypad PIN bawaan sistem lewat aksesibilitas: berhasil di banyak perangkat, gagal di sebagian perangkat/OEM, dan PIN tersimpan tanpa enkripsi tambahan di aplikasi ini. Kosongkan bila Anda memakai kunci Geser."))
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Setelan")
                .setView(ScrollView(this@MainActivity).apply { addView(layout) })
                .setPositiveButton("Simpan") { _, _ ->
                    config.targetPackage = packageInput.text.toString().ifBlank { "id.co.orado" }
                    config.tapDelayMs = delayInput.text.toString().toLongOrNull() ?: 400L
                    config.syncLeadSeconds =
                        (syncInput.text.toString().toIntOrNull() ?: 300).coerceIn(10, 3600)
                    config.pinUnlockEnabled = pinSwitch.isChecked
                    config.lockPin = pinInput.text.toString().filter { it.isDigit() }
                    config.pinLastResult = ""
                    Store.save(this@MainActivity, config)
                    render()
                }
                .setNegativeButton("Batal", null)
                .show()
        })
    }

    /** Ringkasan jam terkoreksi + hasil sinkronisasi terakhir (semua dalam WIB). */
    private fun timeSummary(): String {
        val lead = config.syncLeadSeconds
        val leadText = if (lead % 60 == 0) "${lead / 60} menit" else "$lead detik"
        val result = TimeSync.savedSummary(this)
        val now = TimeSync.clockText(TimeSync.now())
        val state = if (result.isBlank()) "belum pernah disinkronkan" else "terakhir $result"
        return "Waktu WIB $now · koreksi $leadText sebelum jadwal · $state"
    }

    private fun pinSummary(): String {
        val state = if (config.pinUnlockEnabled && config.lockPin.isNotEmpty()) "aktif" else "nonaktif"
        val last = config.pinLastResult.takeIf { it.isNotBlank() }
            ?.let { " · percobaan terakhir: $it" }
            .orEmpty()
        return "Buka kunci PIN: $state$last"
    }

    // ---------------------------------------------------------------- aksi

    private fun runAccount(account: Account, trigger: String) {
        if (!AutoService.isEnabled(this)) {
            toast("Aktifkan layanan aksesibilitas dulu")
            return
        }
        val started = Runner.register(
            context = this,
            account = account,
            targetAt = TimeSync.now(),
            toleranceMs = config.registerToleranceSeconds * 1000L,
            trigger = trigger,
            alreadyPrewarmed = false
        ) { _ ->
            runOnUiThread { render() }
        }
        toast(if (started) "Menjalankan daftar turnamen ${account.label}…" else "Masih ada eksekusi berjalan")
    }

    private fun startRecording(flow: Flow) {
        val service = AutoService.instance
        if (service == null) {
            toast("Aktifkan layanan aksesibilitas dulu")
            return
        }
        toast("Panel rekam muncul — seret judulnya bila menutupi tombol")
        RecorderOverlay(service, flow) { recorded -> saveRecording(flow, recorded) }.show()
    }

    /**
     * Menyimpan hasil rekaman ke berkas konfigurasi.
     *
     * Runner dan SchedulerService membaca konfigurasi lewat Store.load(), jadi
     * langkah wajib ditulis ke disk — bukan hanya ke objek Flow di memori.
     */
    private fun saveRecording(flow: Flow, recorded: List<Step>) {
        if (recorded.isNotEmpty()) {
            val fresh = Store.load(this)
            val target = fresh.flows.firstOrNull { it.id == flow.id }
            if (target == null) {
                toast("Skenario ${flow.name} tidak ditemukan — rekaman dibuang")
            } else {
                target.steps.clear()
                target.steps.addAll(recorded)
                val saved = runCatching { Store.save(this, fresh) }.isSuccess
                if (saved) {
                    toast("${recorded.size} langkah tersimpan ke ${target.name}")
                } else {
                    toast("Gagal menulis konfigurasi ke penyimpanan")
                }
            }
        }
        // Baca ulang dari disk agar tampilan mencerminkan isi yang benar-benar tersimpan.
        config = Store.load(this)
        render()
    }

    private fun showSteps(flow: Flow) {
        if (flow.steps.isEmpty()) {
            toast("Belum ada langkah pada ${flow.name}")
            return
        }
        val labels = flow.steps.mapIndexed { index, step -> "${index + 1}. ${step.describe()}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(flow.name)
            .setItems(labels) { _, index ->
                AlertDialog.Builder(this)
                    .setTitle("Hapus langkah ${index + 1}?")
                    .setMessage(flow.steps[index].describe())
                    .setPositiveButton("Hapus") { _, _ ->
                        flow.steps.removeAt(index)
                        Store.save(this, config)
                        render()
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun accountDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(0))
        }
        val labelInput = EditText(this).apply { hint = "Akun utama"; setTextColor(textColor) }
        val userInput = EditText(this).apply { hint = "username / email"; setTextColor(textColor) }
        val passInput = EditText(this).apply {
            hint = "password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(textColor)
        }
        layout.addView(label("Label"))
        layout.addView(labelInput)
        layout.addView(label("Username"))
        layout.addView(userInput)
        layout.addView(label("Password"))
        layout.addView(passInput)
        layout.addView(small("Password hanya disimpan di penyimpanan privat aplikasi ini."))

        AlertDialog.Builder(this)
            .setTitle("Akun baru")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Simpan") { _, _ ->
                val label = labelInput.text.toString().ifBlank { "Akun ${config.accounts.size + 1}" }
                config.accounts.add(
                    Account(
                        id = Store.newId("acc"),
                        label = label,
                        username = userInput.text.toString().trim(),
                        password = passInput.text.toString()
                    )
                )
                Store.save(this, config)
                render()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun scheduleDialog() {
        if (config.accounts.isEmpty()) {
            toast("Tambah akun dulu")
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(0))
        }
        val labelInput = EditText(this).apply { hint = "Turnamen malam"; setTextColor(textColor) }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                config.accounts.map { "${it.label} · ${it.username}" }
            )
        }
        var hour = 19
        var minute = 55
        val secondInput = EditText(this).apply {
            setText("0")
            hint = "0"
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(textColor)
        }
        val timeButton = Button(this).apply {
            text = String.format(Locale.getDefault(), "Jam: %02d:%02d", hour, minute)
            setOnClickListener {
                TimePickerDialog(
                    this@MainActivity,
                    { _, h, m ->
                        hour = h
                        minute = m
                        text = String.format(Locale.getDefault(), "Jam: %02d:%02d", h, m)
                    },
                    hour,
                    minute,
                    true
                ).show()
            }
        }

        val daysRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val names = listOf("Min", "Sen", "Sel", "Rab", "Kam", "Jum", "Sab")
        val checks = mutableListOf<CheckBox>()
        names.forEachIndexed { index, name ->
            val box = CheckBox(this).apply {
                text = name
                isChecked = true
                textSize = 11f
                setTextColor(textColor)
            }
            checks.add(box)
            daysRow.addView(box)
        }

        layout.addView(label("Nama jadwal"))
        layout.addView(labelInput)
        layout.addView(label("Akun"))
        layout.addView(spinner)
        layout.addView(timeButton)
        layout.addView(label("Detik (0–59) — untuk akurasi klik"))
        layout.addView(secondInput)
        layout.addView(label("Hari"))
        layout.addView(daysRow)
        layout.addView(small("Waktu memakai WIB (GMT+7) hingga detik. Layar dibangunkan dan kunci layar dibuka otomatis 5 menit sebelum jadwal, lalu ORADO dibuka dan tombol daftar diklik tepat pada jam jadwal; lewat ${config.registerToleranceSeconds} detik pendaftaran dilewati. Kunci layar PIN/pola/sidik jari tidak bisa dibuka aplikasi — gunakan kunci \"Geser\" atau buka sendiri sebelum jadwal."))

        AlertDialog.Builder(this)
            .setTitle("Jadwal baru")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Simpan") { _, _ ->
                val days = checks.mapIndexedNotNull { index, box -> if (box.isChecked) index else null }.toMutableList()
                if (days.isEmpty()) {
                    toast("Pilih minimal satu hari")
                    return@setPositiveButton
                }
                val account = config.accounts[spinner.selectedItemPosition]
                config.schedules.add(
                    Schedule(
                        id = Store.newId("sch"),
                        label = labelInput.text.toString().ifBlank { "Jadwal" },
                        accountId = account.id,
                        hour = hour,
                        minute = minute,
                        second = secondInput.text.toString().toIntOrNull()?.coerceIn(0, 59) ?: 0,
                        days = days
                    )
                )
                Store.save(this, config)
                render()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------------------------------------------------------------- bantu

    private fun card(titleText: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(cardBg)
            cornerRadius = dp(12).toFloat()
            setStroke(1, line)
        }
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
        addView(TextView(this@MainActivity).apply {
            text = titleText
            setTextColor(textColor)
            textSize = 15f
            setPadding(0, 0, 0, dp(6))
        })
    }

    private fun horizontal(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun small(text: String, warning: Boolean = false): TextView = TextView(this).apply {
        this.text = text
        setTextColor(if (warning) Color.parseColor("#FDE68A") else muted)
        textSize = 12f
        setPadding(0, 0, 0, dp(6))
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(muted)
        textSize = 11.5f
        setPadding(0, dp(8), 0, 0)
    }

    private fun action(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(accent)
            cornerRadius = dp(8).toFloat()
        }
        setOnClickListener { onClick() }
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(12), dp(4), dp(12), dp(4))
    }

    private fun ghost(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        textSize = 12.5f
        setTextColor(textColor)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#1C2740"))
            cornerRadius = dp(8).toFloat()
            setStroke(1, line)
        }
        setOnClickListener { onClick() }
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }

    // ------------------------------------------- tangkapan layar pendaftaran

    /**
     * Menampilkan tangkapan layar yang diambil Runner selama pendaftaran:
     * sebelum layar dibangunkan, sesudah ORADO terbuka, saat kunci gagal dibuka,
     * setiap langkah pendaftaran, dan hasil akhirnya.
     */
    private fun shotsDialog(run: RunEntry) {
        val files = run.shots.map { File(filesDir, it) }.filter { it.exists() }
        if (files.isEmpty()) {
            toast("Tangkapan layar tidak tersedia (butuh Android 11+ atau sudah dihapus)")
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        layout.addView(small("Diambil otomatis tiap langkah. Ketuk gambar untuk memperbesar, tekan lama untuk menghapus satu foto."))
        layout.addView(small("${files.size} foto · ${sizeText(files)}"))
        files.forEach { file ->
            layout.addView(TextView(this).apply {
                text = file.nameWithoutExtension
                setTextColor(textColor)
                textSize = 12f
                setPadding(0, dp(10), 0, dp(4))
            })
            layout.addView(ImageView(this).apply {
                setImageBitmap(decodeShot(file, 640))
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                setOnClickListener { showShotFull(file) }
                setOnLongClickListener {
                    confirmDeleteShot(run, file)
                    true
                }
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Tangkapan layar — ${run.accountLabel}")
            .setView(ScrollView(this).apply { addView(layout) })
            .setNeutralButton("Hapus semua") { _, _ -> confirmDeleteRunShots(run) }
            .setPositiveButton("Tutup", null)
            .show()
    }

    /** Menghapus satu foto setelah konfirmasi, lalu mencabutnya dari riwayat. */
    private fun confirmDeleteShot(run: RunEntry, file: File) {
        AlertDialog.Builder(this)
            .setTitle("Hapus foto ini?")
            .setMessage("${file.nameWithoutExtension} (${sizeText(listOf(file))})")
            .setPositiveButton("Hapus") { _, _ ->
                deleteShotFile(file)
                val remaining = run.shots.filterNot {
                    File(filesDir, it).absolutePath == file.absolutePath
                }
                Store.updateRunShots(this, run.id, remaining)
                reloadAndRender()
                toast("Foto dihapus")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Menghapus semua foto milik satu eksekusi. */
    private fun confirmDeleteRunShots(run: RunEntry) {
        val files = run.shots.map { File(filesDir, it) }.filter { it.exists() }
        AlertDialog.Builder(this)
            .setTitle("Hapus ${files.size} foto?")
            .setMessage(
                "Tangkapan layar eksekusi ${run.accountLabel} (${sizeText(files)}) akan dihapus. " +
                    "Log teksnya tetap disimpan."
            )
            .setPositiveButton("Hapus semua") { _, _ ->
                files.forEach { deleteShotFile(it) }
                Store.updateRunShots(this, run.id, emptyList())
                reloadAndRender()
                toast("${files.size} foto dihapus")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Menghapus seluruh tangkapan layar dari semua sesi, mis. saat penyimpanan menipis. */
    private fun confirmDeleteAllShots() {
        val root = File(filesDir, "shots")
        val files = root.walkTopDown().filter { it.isFile }.toList()
        AlertDialog.Builder(this)
            .setTitle("Hapus semua tangkapan layar?")
            .setMessage(
                "${files.size} foto dari semua eksekusi (${sizeText(files)}) akan dihapus. " +
                    "Log teks, jadwal, dan pengaturan tidak terpengaruh."
            )
            .setPositiveButton("Hapus semua") { _, _ ->
                files.forEach { deleteShotFile(it) }
                config.runs.filter { it.shots.isNotEmpty() }.forEach { run ->
                    Store.updateRunShots(this, run.id, emptyList())
                }
                reloadAndRender()
                toast("${files.size} foto dihapus")
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun deleteShotFile(file: File) {
        runCatching { file.delete() }
        // Folder sesi yang sudah kosong ikut dibuang agar penyimpanan tidak menyisakan
        // direktori tanpa isi.
        val parent = file.parentFile
        if (parent != null && parent != File(filesDir, "shots") && parent.listFiles()?.isEmpty() != false) {
            runCatching { parent.delete() }
        }
    }

    /** Ukuran total foto dalam KB/MB agar jelas berapa ruang yang dibebaskan. */
    private fun sizeText(files: List<File>): String {
        val bytes = files.sumOf { it.length() }
        return if (bytes >= 1024L * 1024L) {
            String.format(Locale("id", "ID"), "%.1f MB", bytes / 1024.0 / 1024.0)
        } else {
            "${(bytes / 1024L).coerceAtLeast(1L)} KB"
        }
    }

    /** Memuat ulang config dari penyimpanan sebelum menggambar ulang kartu. */
    private fun reloadAndRender() {
        config = Store.load(this)
        render()
    }

    private fun showShotFull(file: File) {
        val view = ImageView(this).apply {
            setImageBitmap(decodeShot(file, 1600))
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        AlertDialog.Builder(this)
            .setTitle(file.nameWithoutExtension)
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Tutup", null)
            .show()
    }

    /** Membaca tangkapan layar dengan penskalaan agar tidak kehabisan memori. */
    private fun decodeShot(file: File, maxWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxWidth) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
