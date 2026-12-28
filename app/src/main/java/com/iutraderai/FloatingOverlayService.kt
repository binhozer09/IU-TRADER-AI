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
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

class FloatingOverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private var panel: View? = null
    private lateinit var details: LinearLayout
    private lateinit var title: TextView
    private lateinit var trendValue: TextView
    private lateinit var signalValue: TextView
    private lateinit var confirmationValue: TextView
    private lateinit var detailValue: TextView
    private lateinit var previewImage: ImageView
    private lateinit var captureDot: View
    private lateinit var params: WindowManager.LayoutParams
    private var receiverRegistered = false

    private val frameReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ScreenCaptureService.ACTION_CAPTURE_STOPPED) {
                previewImage.setImageDrawable(null)
                captureDot.background = rounded(0xFF778196.toInt(), 0, 0, 20)
            } else if (intent?.action == CloudAssistEngine.ACTION_CLOUD_STATUS) {
                // A validação remota é auxiliar: nunca substitui a confirmação da
                // análise visual local nem transforma HTTP 404 em falha de leitura.
                val status = intent.getStringExtra(CloudAssistEngine.EXTRA_CLOUD_STATUS).orEmpty()
                val note = intent.getStringExtra(CloudAssistEngine.EXTRA_CLOUD_NOTE).orEmpty()
                confirmationValue.contentDescription = listOf(status, note)
                    .filter { it.isNotBlank() }.joinToString(" • ")
            } else {
                updateAnalysis(intent)
                val bytes = intent?.getByteArrayExtra(ScreenCaptureService.EXTRA_PREVIEW_JPEG)
                if (bytes != null && bytes.isNotEmpty()) {
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bitmap != null) {
                        previewImage.setImageBitmap(bitmap)
                        captureDot.background = rounded(0xFF00E58B.toInt(), 0, 0, 20)
                    }
                }
            }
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
        val previewFrame = FrameLayout(this).apply {
            background = rounded(0xFF07101D.toInt(), 0xFF00E58B.toInt(), 2, 9)
            clipToOutline = true
        }
        previewImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF07101D.toInt())
            contentDescription = "Prévia real da tela capturada"
        }
        previewFrame.addView(previewImage, FrameLayout.LayoutParams(-1, -1))
        captureDot = View(this).apply {
            background = rounded(0xFF778196.toInt(), 0, 0, 20)
            elevation = dp(3).toFloat()
        }
        previewFrame.addView(captureDot, FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(3); marginEnd = dp(3)
        })
        header.addView(previewFrame, LinearLayout.LayoutParams(dp(66), dp(66)))

        header.setOnTouchListener(dragListener())
        content.addView(header)

        details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        trendValue = text("Em avaliação", 16f, 0xFFEAF0FF.toInt(), true)
        signalValue = text("AGUARDANDO", 17f, 0xFFFFD52A.toInt(), true)
        confirmationValue = text("Pendente", 16f, 0xFFEAF0FF.toInt(), true)
        detailValue = text("Aguardando diagnóstico do quadro capturado...", 10f, 0xFF9CA3AF.toInt()).apply { maxLines = 4 }

        addInfoRow(details, "↗", "Tendência:", trendValue, 0xFF14DDBB.toInt())
        addInfoRow(details, "◎", "Sinal:", signalValue, 0xFF14DDBB.toInt())
        addInfoRow(details, "✓", "Confirmação:", confirmationValue, 0xFF00D987.toInt())
        details.addView(detailValue)

        val separator = View(this).apply { setBackgroundColor(0xFF159F9D.toInt()) }
        details.addView(separator, LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })

        content.addView(details)
        val calibrate = actionButton("CALIBRAR AUTOMATICAMENTE").apply {
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                val running = getSharedPreferences("capture_runtime", MODE_PRIVATE).getBoolean("running", false)
                if (!running) {
                    detailValue.text = "Inicie CAPTURAR TELA antes de calibrar. Mantenha o gráfico aberto."
                } else {
                    startService(Intent(this@FloatingOverlayService, ScreenCaptureService::class.java)
                        .setAction(ScreenCaptureService.ACTION_AUTO_CALIBRATE))
                    detailValue.text = "Calibragem solicitada. Analisando o próximo quadro capturado do gráfico..."
                }
            }
        }
        content.addView(calibrate, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(8) })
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

        val filter = IntentFilter(ScreenCaptureService.ACTION_FRAME_STATUS).apply {
            addAction(CloudAssistEngine.ACTION_CLOUD_STATUS)
            addAction(ScreenCaptureService.ACTION_CAPTURE_STOPPED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(frameReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(frameReceiver, filter)
        receiverRegistered = true
        val saved=getSharedPreferences("latest_frame_status",MODE_PRIVATE)
        if(saved.contains(ScreenCaptureService.EXTRA_FRAME_STATUS)){
            val restored=Intent(ScreenCaptureService.ACTION_FRAME_STATUS).apply{
                putExtra(ScreenCaptureService.EXTRA_FRAME_STATUS,saved.getString(ScreenCaptureService.EXTRA_FRAME_STATUS,""))
                putExtra(ScreenCaptureService.EXTRA_SIGNAL,saved.getString(ScreenCaptureService.EXTRA_SIGNAL,"AGUARDANDO"))
                putExtra(ScreenCaptureService.EXTRA_TREND,saved.getString(ScreenCaptureService.EXTRA_TREND,"Em avaliação"))
                putExtra(ScreenCaptureService.EXTRA_CONFIRMATION,saved.getString(ScreenCaptureService.EXTRA_CONFIRMATION,"Pendente"))
                putExtra(ScreenCaptureService.EXTRA_DETAIL,saved.getString(ScreenCaptureService.EXTRA_DETAIL,""))
            }
            updateAnalysis(restored)
        }
        confirmationValue.text = getSharedPreferences("cloud_assist", MODE_PRIVATE)
            .getString("status", CloudAssistEngine.status(this)) ?: CloudAssistEngine.status(this)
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

    private fun updateAnalysis(intent: Intent?) {
        if (intent == null) return

        // Prefere campos estruturados; o texto multilinha é apenas fallback.
        val raw = intent.getStringExtra(ScreenCaptureService.EXTRA_FRAME_STATUS).orEmpty()
        val lines = raw.lines()
        val signalLine = intent.getStringExtra(ScreenCaptureService.EXTRA_SIGNAL)
            ?: lines.getOrNull(2).orEmpty()
        val trendLine = intent.getStringExtra(ScreenCaptureService.EXTRA_TREND)
            ?: lines.getOrNull(3)?.substringBefore(" • ").orEmpty()
        detailValue.text = intent.getStringExtra(ScreenCaptureService.EXTRA_DETAIL).orEmpty().take(500)
        val confirmationLine = intent.getStringExtra(ScreenCaptureService.EXTRA_CONFIRMATION)
            ?: lines.getOrNull(3)?.substringAfter(" • ", "").orEmpty()

        val signal = when {
            signalLine.startsWith("CALL", ignoreCase = true) ->
                if (signalLine.contains("PRÉVIA", ignoreCase = true)) "CALL • PRÉVIA" else "CALL • EXPERIMENTAL"
            signalLine.startsWith("PUT", ignoreCase = true) ->
                if (signalLine.contains("PRÉVIA", ignoreCase = true)) "PUT • PRÉVIA" else "PUT • EXPERIMENTAL"
            else -> "AGUARDANDO"
        }
        signalValue.text = signal
        signalValue.setTextColor(when {
            signal.startsWith("CALL") -> 0xFF00E58B.toInt()
            signal.startsWith("PUT") -> 0xFFFF5964.toInt()
            else -> 0xFFFFD52A.toInt()
        })

        trendValue.text = when {
            trendLine.contains("alta", ignoreCase = true) -> "Alta"
            trendLine.contains("baixa", ignoreCase = true) -> "Baixa"
            trendLine.contains("lateral", ignoreCase = true) -> "Lateral"
            else -> "Em avaliação"
        }

        confirmationValue.text = when {
            confirmationLine.contains("falha", ignoreCase = true) ||
                confirmationLine.contains("indisponível", ignoreCase = true) -> "Falha na leitura do quadro"
            confirmationLine.contains("leitura insuficiente", ignoreCase = true) ||
                confirmationLine.contains("dados insuficientes", ignoreCase = true) ||
                confirmationLine.contains("poucos elementos", ignoreCase = true) -> "Leitura insuficiente"
            confirmationLine.contains("aquecimento", ignoreCase = true) -> confirmationLine
            confirmationLine.contains("consolidação", ignoreCase = true) -> "Consolidação"
            confirmationLine.contains("bloqueio", ignoreCase = true) ||
                confirmationLine.contains("bloqueado", ignoreCase = true) -> "Bloqueio por nível"
            confirmationLine.contains("alinhados", ignoreCase = true) -> "Indicadores alinhados"
            confirmationLine.isNotBlank() -> confirmationLine
            else -> "Analisando dados"
        }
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
                    params.x = p[0] + (event.rawX.toInt() - p[2])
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
