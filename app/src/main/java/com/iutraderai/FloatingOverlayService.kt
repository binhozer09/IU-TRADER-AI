package com.iutraderai

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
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
    private lateinit var title: TextView
    private lateinit var trendValue: TextView
    private lateinit var signalValue: TextView
    private lateinit var confirmationValue: TextView
    private lateinit var pauseButton: TextView
    private lateinit var params: WindowManager.LayoutParams
    private var receiverRegistered = false

    private val frameReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!paused) updateAnalysis(
                intent?.getStringExtra(ScreenCaptureService.EXTRA_FRAME_STATUS) ?: ""
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (panel == null) showPanel()
        return START_NOT_STICKY
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, stroke: Int = 0, strokeWidth: Int = 0, radius: Int = 24): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            if (strokeWidth > 0) setStroke(dp(strokeWidth), stroke)
        }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun showPanel() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(0xF5081425.toInt(), 0xFF19D9C5.toInt(), 2, 26)
            elevation = dp(12).toFloat()
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(BrainMark(this), LinearLayout.LayoutParams(dp(54), dp(54)))
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, 0, 0)
        }
        title = text("IU TRADER AI", 21f, 0xFFF4F7FF.toInt(), true)
        heading.addView(title)
        heading.addView(text("●  ANALISANDO", 12f, 0xFF00E58B.toInt(), true))
        header.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))

        val pauseTop = text("Ⅱ", 24f, 0xFFFFFFFF.toInt(), true).apply {
            gravity = Gravity.CENTER
            background = rounded(0xFF29364D.toInt(), 0xFF52617A.toInt(), 1, 50)
        }
        header.addView(pauseTop, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            marginEnd = dp(8)
        })
        pauseTop.setOnClickListener { togglePause() }

        val close = text("×", 29f, 0xFFFFFFFF.toInt(), false).apply {
            gravity = Gravity.CENTER
            background = rounded(0xFF29364D.toInt(), 0xFF52617A.toInt(), 1, 50)
        }
        header.addView(close, LinearLayout.LayoutParams(dp(42), dp(42)))
        close.setOnClickListener { stopSelf() }
        header.setOnTouchListener(dragListener())
        content.addView(header)

        details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        trendValue = text("Em avaliação", 16f, 0xFFEAF0FF.toInt(), true)
        signalValue = text("AGUARDANDO", 17f, 0xFFFFD52A.toInt(), true)
        confirmationValue = text("Pendente", 16f, 0xFFEAF0FF.toInt(), true)

        addInfoRow(details, "↗", "Tendência:", trendValue, 0xFF14DDBB.toInt())
        addInfoRow(details, "◎", "Sinal:", signalValue, 0xFF14DDBB.toInt())
        addInfoRow(details, "✓", "Confirmação:", confirmationValue, 0xFF00D987.toInt())

        val separator = View(this).apply { setBackgroundColor(0xFF159F9D.toInt()) }
        details.addView(separator, LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pauseButton = actionButton("Ⅱ   PAUSAR IA")
        buttons.addView(pauseButton, LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginEnd = dp(8)
        })
        pauseButton.setOnClickListener { togglePause() }
        val minimize = actionButton("⌄   MINIMIZAR")
        buttons.addView(minimize, LinearLayout.LayoutParams(0, dp(50), 1f).apply {
            marginStart = dp(8)
        })
        minimize.setOnClickListener { setExpanded(false) }
        details.addView(buttons)

        content.addView(details)
        val grip = text("━━", 14f, 0xFF8996AB.toInt(), true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }
        content.addView(grip)

        params = WindowManager.LayoutParams(
            dp(320), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(150)
        }
        panel = content
        windowManager.addView(content, params)

        val filter = IntentFilter(ScreenCaptureService.ACTION_FRAME_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(frameReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(frameReceiver, filter)
        receiverRegistered = true
    }

    private fun addInfoRow(parent: LinearLayout, icon: String, label: String, value: TextView, iconColor: Int) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(5), 0, dp(5))
        }
        row.addView(text(icon, 25f, iconColor, true), LinearLayout.LayoutParams(dp(40), -2))
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        column.addView(text(label + " ", 15f, 0xFFEAF0FF.toInt(), true))
        column.addView(value)
        row.addView(column)
        parent.addView(row)
    }

    private fun actionButton(label: String) = text(label, 14f, 0xFFF4F6FF.toInt(), true).apply {
        gravity = Gravity.CENTER
        background = rounded(0xFF303B52.toInt(), 0xFF53617A.toInt(), 1, 32)
    }

    private fun updateAnalysis(raw: String) {
        val signal = when {
            raw.contains("CALL", true) -> "CALL • EXPERIMENTAL"
            raw.contains("PUT", true) -> "PUT • EXPERIMENTAL"
            else -> "AGUARDANDO"
        }
        signalValue.text = signal
        signalValue.setTextColor(when {
            signal.startsWith("CALL") -> 0xFF00E58B.toInt()
            signal.startsWith("PUT") -> 0xFFFF5964.toInt()
            else -> 0xFFFFD52A.toInt()
        })
        trendValue.text = when {
            raw.contains("alinhados para alta", true) -> "Alta confirmada"
            raw.contains("alinhados para baixa", true) -> "Baixa confirmada"
            raw.contains("Poucos candles", true) -> "Em avaliação"
            else -> "Em avaliação"
        }
        confirmationValue.text = when {
            signal.startsWith("CALL") || signal.startsWith("PUT") -> "Confluência detectada"
            raw.contains("Confluência insuficiente", true) -> "Insuficiente"
            else -> "Pendente"
        }
    }

    private fun togglePause() {
        paused = !paused
        pauseButton.text = if (paused) "▶   RETOMAR IA" else "Ⅱ   PAUSAR IA"
        if (paused) {
            signalValue.text = "PAUSADO"
            signalValue.setTextColor(0xFFFFD52A.toInt())
            confirmationValue.text = "Análise interrompida"
        } else {
            signalValue.text = "AGUARDANDO"
            confirmationValue.text = "Aguardando leitura"
        }
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        details.visibility = if (expanded) View.VISIBLE else View.GONE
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

    private class BrainMark(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF16E5D2.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3.2f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = resources.displayMetrics.density
            canvas.save()
            canvas.scale(width / (54f * s), height / (54f * s))
            val p = Path().apply {
                moveTo(26, 8); cubicTo(18, 1, 8, 7, 10, 17)
                cubicTo(3, 21, 7, 32, 12, 34); cubicTo(10, 44, 21, 49, 26, 42)
                moveTo(28, 8); cubicTo(36, 1, 46, 7, 44, 17)
                cubicTo(51, 21, 47, 32, 42, 34); cubicTo(44, 44, 33, 49, 28, 42)
                moveTo(27, 7); lineTo(27, 44)
                moveTo(12, 18); cubicTo(19, 15, 20, 23, 16, 26)
                moveTo(13, 34); cubicTo(20, 29, 23, 35, 20, 39)
                moveTo(42, 18); cubicTo(35, 15, 34, 23, 38, 26)
                moveTo(41, 34); cubicTo(34, 29, 31, 35, 34, 39)
            }
            canvas.drawPath(p, paint)
            canvas.drawCircle(19f, 16f, 2f, paint)
            canvas.drawCircle(35f, 16f, 2f, paint)
            canvas.drawCircle(17f, 31f, 2f, paint)
            canvas.drawCircle(37f, 31f, 2f, paint)
            canvas.restore()
        }
    }
}
