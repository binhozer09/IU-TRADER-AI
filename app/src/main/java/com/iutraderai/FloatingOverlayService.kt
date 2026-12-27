package com.iutraderai

import android.app.Service
import android.content.Intent
import android.graphics.PixelFormat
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (panel == null) showPanel()
        return START_NOT_STICKY
    }

    private fun showPanel() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 14, 18, 14)
            setBackgroundColor(0xEE101827.toInt())
        }
        content.addView(TextView(this).apply {
            text = "IU TRADER AI  •  PRÉVIA"
            textSize = 14f
            setTextColor(0xFF7DD3FC.toInt())
        })
        val status = TextView(this).apply {
            text = "SINAL: AGUARDANDO\nTendência: ainda não analisada\nConfirmação: pendente"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 12, 0, 12)
        }
        content.addView(status)
        val controls = LinearLayout(this)
        controls.addView(TextView(this).apply {
            text = " PAUSAR "
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(8, 8, 8, 8)
            setOnClickListener { status.text = "SINAL: AGUARDANDO\nAnálise pausada." }
        })
        controls.addView(TextView(this).apply {
            text = " FECHAR "
            setTextColor(0xFFFFB4AB.toInt())
            setPadding(8, 8, 8, 8)
            setOnClickListener { stopSelf() }
        })
        content.addView(controls)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; x = 16; y = 180 }

        content.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchX = 0f
            private var touchY = 0f
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x; startY = params.y
                        touchX = event.rawX; touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = startX - (event.rawX - touchX).toInt()
                        params.y = startY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(content, params)
                        return true
                    }
                }
                return false
            }
        })
        panel = content
        windowManager.addView(content, params)
    }

    override fun onDestroy() {
        panel?.let { if (::windowManager.isInitialized) windowManager.removeView(it) }
        panel = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
