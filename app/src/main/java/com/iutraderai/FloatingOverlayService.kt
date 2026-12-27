package com.iutraderai

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class FloatingOverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private var panel: View? = null
    private var expanded = true
    private var paused = false
    private lateinit var details: LinearLayout
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var params: WindowManager.LayoutParams
    private var receiverRegistered = false

    private val frameReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!paused) status.text = intent?.getStringExtra(ScreenCaptureService.EXTRA_FRAME_STATUS)
                ?: "SINAL: AGUARDANDO"
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (panel == null) showPanel()
        return START_NOT_STICKY
    }

    private fun showPanel() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 12, 16, 12)
            setBackgroundColor(0xF0141D2B.toInt())
        }
        title = TextView(this).apply {
            text = "IU TRADER AI     •     ARRASTE AQUI"
            textSize = 13f
            setTextColor(0xFF67E8F9.toInt())
            setPadding(4, 4, 4, 10)
        }
        content.addView(title)
        details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            text = "SINAL: AGUARDANDO\nCaptura: não iniciada\nLeitura técnica em calibração"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(4, 8, 4, 12)
        }
        details.addView(status)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(control("PAUSAR") {
            paused = !paused
            status.text = if (paused) "ANÁLISE PAUSADA\nNenhum sinal será apresentado."
            else "SINAL: AGUARDANDO\nAguardando próximo quadro da captura."
        })
        controls.addView(control("MINIMIZAR") { setExpanded(false) })
        controls.addView(control("FECHAR") { stopSelf() })
        details.addView(controls)
        content.addView(details)

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 16; y = 180 }

        title.setOnTouchListener(dragListener())
        panel = content
        windowManager.addView(content, params)
        val filter = IntentFilter(ScreenCaptureService.ACTION_FRAME_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(frameReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(frameReceiver, filter)
        receiverRegistered = true
    }

    private fun control(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 11f
        setTextColor(0xFFFFFFFF.toInt())
        setPadding(10, 12, 10, 12)
        setOnClickListener { action() }
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        details.visibility = if (expanded) View.VISIBLE else View.GONE
        title.text = if (expanded) "IU TRADER AI     •     ARRASTE AQUI" else "IU AI  •  TOQUE PARA ABRIR"
        if (expanded) {
            title.setOnTouchListener(dragListener())
            title.setOnClickListener(null)
        } else {
            title.setOnTouchListener(null)
            title.setOnClickListener { setExpanded(true) }
        }
        panel?.let { windowManager.updateViewLayout(it, params) }
    }

    private fun dragListener() = View.OnTouchListener { view, event ->
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                view.tag = intArrayOf(params.x, params.y, event.rawX.toInt(), event.rawY.toInt())
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val p = view.tag as? IntArray
                if (p != null) {
                    params.x = p[0] - (event.rawX.toInt() - p[2])
                    params.y = p[1] + (event.rawY.toInt() - p[3])
                    panel?.let { windowManager.updateViewLayout(it, params) }
                }
                true
            }
            else -> false
        }
    }

    override fun onDestroy() {
        if (receiverRegistered) unregisterReceiver(frameReceiver)
        panel?.let { if (::windowManager.isInitialized) windowManager.removeView(it) }
        panel = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
