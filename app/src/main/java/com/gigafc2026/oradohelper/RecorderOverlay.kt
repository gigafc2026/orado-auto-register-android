package com.gigafc2026.oradohelper

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Perekam langkah berbasis panel mengambang.
 *
 * Alur: panel kecil selalu bisa diketuk. Tombol "Klik" memasang lapisan
 * transparan satu kali; ketukan berikutnya dicatat sebagai koordinat lalu
 * lapisan dilepas sehingga Anda bisa berinteraksi normal dengan ORADO.
 * "Ketik" mengambil teks yang akan direkam, "Tunggu" menambah jeda.
 */
class RecorderOverlay(
    private val service: AutoService,
    private val flow: Flow,
    private val onClose: () -> Unit
) {

    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var panelView: View? = null
    private var captureView: View? = null
    private var countLabel: TextView? = null
    private val steps = mutableListOf<Step>()
    private var armed = false

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (panelView != null) return

        val panel = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1A2333"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        val title = TextView(service).apply {
            text = "Rekam: ${flow.name}"
            setTextColor(Color.parseColor("#E6EBF5"))
            textSize = 13f
        }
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

        panel.addView(title)
        panel.addView(countLabel)
        panel.addView(row1)
        panel.addView(row2)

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

        runCatching { windowManager.addView(panel, params) }
            .onSuccess { panelView = panel }
            .onFailure { toast("Panel rekam gagal dipasang: ${it.message}") }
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
        capture.setOnTouchListener { view, event ->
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

    private fun askText() {
        val dialog = android.app.AlertDialog.Builder(service)
            .setTitle("Teks untuk diketik")
            .setMessage("Gunakan {{username}} atau {{password}} agar diisi otomatis per akun.")
            .create()

        val input = EditText(service).apply {
            hint = "{{username}}"
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        dialog.setView(input)
        dialog.setButton(android.app.AlertDialog.BUTTON_POSITIVE, "Tambah") { _, _ ->
            val text = input.text.toString()
            if (text.isNotEmpty()) addStep(Step(type = "type", text = text))
        }
        dialog.setButton(android.app.AlertDialog.BUTTON_NEGATIVE, "Batal") { _, _ -> }
        dialog.show()
    }

    private fun addStep(step: Step) {
        steps.add(step)
        countLabel?.text = "${steps.size} langkah — ${step.describe()}"
    }

    private fun close(discard: Boolean) {
        disarmCapture()
        panelView?.let { view -> runCatching { windowManager.removeView(view) } }
        panelView = null
        if (!discard && steps.isNotEmpty()) {
            flow.steps.clear()
            flow.steps.addAll(steps)
            toast("${steps.size} langkah tersimpan ke \"${flow.name}\"")
        }
        onClose()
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
