package com.gigafc2026.oradohelper

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Perekam langkah berbasis panel mengambang.
 *
 * Alur: panel kecil selalu bisa diketuk dan bisa **digeser** (seret judul atau
 * ikon ≡) supaya tidak menutupi tombol ORADO yang akan diklik. Tombol "Klik" memasang lapisan
 * transparan satu kali; ketukan berikutnya dicatat sebagai koordinat lalu
 * lapisan dilepas sehingga Anda bisa berinteraksi normal dengan ORADO.
 * "Ketik" membuka kartu isian di lapisan overlay, "Tunggu" menambah jeda.
 *
 * Catatan penting: semua jendela di sini memakai TYPE_ACCESSIBILITY_OVERLAY.
 * Jangan pernah memakai AlertDialog/Dialog dari kelas ini — konteksnya Service
 * tanpa window token, sehingga show() melempar BadTokenException dan aplikasi
 * langsung ditutup.
 */
class RecorderOverlay(
    private val service: AutoService,
    private val flow: Flow,
    private val onSave: (List<Step>) -> Unit
) {

    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var panelView: View? = null
    private var captureView: View? = null
    private var inputView: View? = null
    private var countLabel: TextView? = null
    private val steps = mutableListOf<Step>()
    private var armed = false

    // Posisi panel disimpan agar bisa diubah lewat seret (drag).
    private var panelParams: WindowManager.LayoutParams? = null
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (panelView != null) return

        val panel = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1A2333"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        val grip = TextView(service).apply {
            text = "\u2261"
            setTextColor(Color.parseColor("#3B82F6"))
            textSize = 18f
            setPadding(0, 0, dp(6), 0)
        }
        val title = TextView(service).apply {
            text = "Rekam: ${flow.name}"
            setTextColor(Color.parseColor("#E6EBF5"))
            textSize = 13f
        }
        val dragHint = TextView(service).apply {
            text = "seret untuk memindah"
            setTextColor(Color.parseColor("#6B7A93"))
            textSize = 11f
            setPadding(dp(8), 0, 0, 0)
        }
        val header = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(grip)
        header.addView(title)
        header.addView(dragHint)
        countLabel = TextView(service).apply {
            text = "0 langkah"
            setTextColor(Color.parseColor("#93A1BB"))
            textSize = 12f
        }

        val row1 = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(smallButton("Klik") { armCapture() })
        row1.addView(smallButton("Ketik") { askText() })
        row1.addView(smallButton("Tunggu") {
            addStep(Step(type = "wait", ms = 1500))
        })

        val row2 = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(smallButton("Kembali") { addStep(Step(type = "back")) })
        row2.addView(smallButton("Batal") { close(discard = true) })
        row2.addView(primaryButton("Simpan") { close(discard = false) })

        panel.addView(header)
        panel.addView(countLabel)
        panel.addView(row1)
        panel.addView(row2)

        // Judul, ikon ≡, keterangan, dan latar panel dipakai sebagai pegangan geser.
        // Tombol tetap menangani ketukannya sendiri karena anak view menelan sentuhan
        // lebih dulu, jadi menggeser tidak akan menekan tombol tanpa sengaja.
        attachDrag(grip)
        attachDrag(title)
        attachDrag(dragHint)
        attachDrag(panel)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8)
            y = dp(90)
        }

        panelParams = params
        runCatching { windowManager.addView(panel, params) }
            .onSuccess { panelView = panel }
            .onFailure { toast("Panel rekam gagal dipasang: ${it.message}") }
    }

    /**
     * Menjadikan sebuah view sebagai pegangan geser panel.
     *
     * Perpindahan dihitung dari **selisih** gerakan jari, bukan dari posisi mentah
     * layar, karena asal koordinat jendela overlay bisa berbeda dari koordinat
     * layar (status bar / potongan layar) — dengan selisih, panel tidak meloncat
     * saat pertama kali disentuh. Posisi dibatasi agar panel tidak keluar layar.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(handle: View) {
        handle.setOnTouchListener { _, event ->
            val params = panelParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartRawX = event.rawX
                    dragStartRawY = event.rawY
                    dragStartX = params.x
                    dragStartY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val screen = service.screenSize()
                    val maxX = (screen.x - (panelView?.width ?: 0)).coerceAtLeast(0)
                    val maxY = (screen.y - (panelView?.height ?: 0)).coerceAtLeast(0)
                    params.x = (dragStartX + (event.rawX - dragStartRawX)).toInt()
                        .coerceIn(0, maxX)
                    params.y = (dragStartY + (event.rawY - dragStartRawY)).toInt()
                        .coerceIn(0, maxY)
                    panelView?.let { view ->
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun armCapture() {
        if (armed) return
        val capture = View(service)
        capture.setBackgroundColor(Color.parseColor("#22000000"))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        capture.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val size = service.screenSize()
                val fx = (event.rawX / size.x).toDouble()
                val fy = (event.rawY / size.y).toDouble()
                addStep(Step(type = "tap", x = fx, y = fy))
                disarmCapture()
            }
            true
        }
        runCatching { windowManager.addView(capture, params) }
            .onSuccess {
                captureView = capture
                armed = true
                toast("Ketuk posisi tombol yang ingin diklik")
            }
            .onFailure { toast("Gagal memasang lapisan rekam: ${it.message}") }
    }

    private fun disarmCapture() {
        captureView?.let { view -> runCatching { windowManager.removeView(view) } }
        captureView = null
        armed = false
    }

    /**
     * Kartu isian teks. Sengaja berupa jendela overlay yang bisa menerima fokus
     * (tanpa FLAG_NOT_FOCUSABLE) agar keyboard muncul — bukan dialog, karena
     * dialog dari Service akan crash. Bila peranti tetap tidak memunculkan
     * keyboard, teks masih bisa dimasukkan lewat tombol cepat atau Tempel.
     */
    private fun askText() {
        if (inputView != null) return
        disarmCapture()

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1A2333"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        card.addView(TextView(service).apply {
            text = "Teks untuk diketik"
            setTextColor(Color.parseColor("#E6EBF5"))
            textSize = 13f
        })
        card.addView(TextView(service).apply {
            text = "Gunakan {{username}} / {{password}} agar terisi otomatis per akun."
            setTextColor(Color.parseColor("#93A1BB"))
            textSize = 11f
            setPadding(0, dp(2), 0, dp(6))
        })

        val input = EditText(service).apply {
            hint = "{{username}}"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6B7A93"))
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.parseColor("#0F1726"))
        }
        card.addView(input)

        val quick = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        quick.addView(smallButton("{{username}}") { insert(input, "{{username}}") })
        quick.addView(smallButton("{{password}}") { insert(input, "{{password}}") })
        quick.addView(smallButton("Tempel") {
            val clip = pastedText()
            if (clip.isEmpty()) toast("Papan klip kosong") else insert(input, clip)
        })
        card.addView(quick)

        val actions = LinearLayout(service).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(smallButton("Batal") { closeInput() })
        actions.addView(primaryButton("Tambah") {
            val text = input.text.toString()
            if (text.isEmpty()) {
                toast("Isi teks dulu, atau pakai tombol {{username}}")
            } else {
                addStep(Step(type = "type", text = text))
                closeInput()
            }
        })
        card.addView(actions)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = dp(90)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        runCatching { windowManager.addView(card, params) }
            .onSuccess {
                inputView = card
                input.requestFocus()
                input.post {
                    runCatching {
                        service.getSystemService(InputMethodManager::class.java)
                            ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                    }
                }
            }
            .onFailure { toast("Kolom teks gagal dibuka: ${it.message}") }
    }

    private fun insert(input: EditText, text: String) {
        if (text.isEmpty()) return
        runCatching {
            val pos = input.selectionStart.takeIf { it >= 0 } ?: input.text.length
            input.text.insert(pos.coerceAtMost(input.text.length), text)
            input.setSelection(input.text.length)
        }.onFailure {
            input.setText(input.text.toString() + text)
            input.setSelection(input.text.length)
        }
    }

    private fun pastedText(): String = runCatching {
        val clipboard = service.getSystemService(ClipboardManager::class.java)
        val clip = clipboard?.primaryClip ?: return ""
        if (clip.itemCount <= 0) "" else clip.getItemAt(0).coerceToText(service)?.toString().orEmpty()
    }.getOrDefault("")

    private fun closeInput() {
        runCatching {
            service.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(inputView?.windowToken, 0)
        }
        inputView?.let { view -> runCatching { windowManager.removeView(view) } }
        inputView = null
    }

    private fun addStep(step: Step) {
        steps.add(step)
        countLabel?.text = "${steps.size} langkah — ${step.describe()}"
    }

    private fun close(discard: Boolean) {
        closeInput()
        disarmCapture()
        panelView?.let { view -> runCatching { windowManager.removeView(view) } }
        panelView = null
        panelParams = null

        // Hasil rekaman hanya dilaporkan ke pemanggil; penulisan ke disk dilakukan
        // MainActivity. Jangan menulis langsung ke objek flow di memori, karena
        // konfigurasi selalu dibaca ulang dari berkas dan perubahan itu akan hilang.
        onSave(if (discard) emptyList() else steps.toList())
    }

    private fun smallButton(label: String, action: () -> Unit): Button =
        Button(service).apply {
            text = label
            textSize = 12f
            setTextColor(Color.parseColor("#E6EBF5"))
            background = rounded(Color.parseColor("#2A3550"))
            setOnClickListener { action() }
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

    private fun primaryButton(label: String, action: () -> Unit): Button =
        Button(service).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            background = rounded(Color.parseColor("#3B82F6"))
            setOnClickListener { action() }
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }

    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(8).toFloat()
    }

    private fun dp(value: Int): Int = (value * service.resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
    }
}
