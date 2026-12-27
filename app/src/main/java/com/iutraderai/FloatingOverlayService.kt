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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_SECURE,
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
        val normalized = raw.lowercase()
        val signal = when {
            normalized.contains("call") -> "CALL • EXPERIMENTAL"
            normalized.contains("put") -> "PUT • EXPERIMENTAL"
            normalized.contains("aguardando") || normalized.contains("dados insuficientes") ->
                "AGUARDANDO"
            else -> "AGUARDANDO"
        }
        signalValue.text = signal
        signalValue.setTextColor(when {
            signal.startsWith("CALL") -> 0xFF00E58B.toInt()
            signal.startsWith("PUT") -> 0xFFFF5964.toInt()
            else -> 0xFFFFD52A.toInt()
        })

        trendValue.text = when {
            normalized.contains("tendência alta") || normalized.contains("alta •") ||
                normalized.contains("trend: alta") -> "Alta"
            normalized.contains("tendência baixa") || normalized.contains("baixa •") ||
                normalized.contains("trend: baixa") -> "Baixa"
            normalized.contains("lateral") -> "Lateral"
            normalized.contains("aguardando 34 candles") -> "Aguardando candles"
            else -> "Em avaliação"
        }
        confirmationValue.text = when {
            normalized.contains("dados insuficientes") || normalized.contains("aguardando 34 candles") ->
                "Leitura insuficiente"
            normalized.contains("consolidação detectada") -> "Consolidação"
            normalized.contains("indicadores alinhados") || signal.startsWith("CALL") ||
                signal.startsWith("PUT") -> "Indicadores alinhados"
            normalized.contains("confluência insuficiente") -> "Critérios não alinhados"
            else -> "Analisando dados"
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
                moveTo(26f, 8f); cubicTo(18f, 1f, 8f, 7f, 10f, 17f)
                cubicTo(3f, 21f, 7f, 32f, 12f, 34f); cubicTo(10f, 44f, 21f, 49f, 26f, 42f)
                moveTo(28f, 8f); cubicTo(36f, 1f, 46f, 7f, 44f, 17f)
                cubicTo(51f, 21f, 47f, 32f, 42f, 34f); cubicTo(44f, 44f, 33f, 49f, 28f, 42f)
                moveTo(27f, 7f); lineTo(27f, 44f)
                moveTo(12f, 18f); cubicTo(19f, 15f, 20f, 23f, 16f, 26f)
                moveTo(13f, 34f); cubicTo(20f, 29f, 23f, 35f, 20f, 39f)
                moveTo(42f, 18f); cubicTo(35f, 15f, 34f, 23f, 38f, 26f)
                moveTo(41f, 34f); cubicTo(34f, 29f, 31f, 35f, 34f, 39f)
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
