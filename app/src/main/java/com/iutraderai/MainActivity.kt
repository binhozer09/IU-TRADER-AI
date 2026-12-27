package com.iutraderai

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView

class MainActivity : Activity() {
    private val captureRequest = 4102
    private lateinit var permissionStatus: TextView
    private lateinit var historyStatus: TextView
    private var waitingForOverlayPermission = false
    private val timeframes = listOf("5s", "15s", "30s", "1m", "5m", "15m", "1h", "4h")
    private val calibrationBars = mutableMapOf<String, SeekBar>()
    private val calibrationLabels = mutableMapOf<String, TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 30, 24, 30)
            setBackgroundColor(0xFF0B1220.toInt())
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(scroll)
        scroll.addView(content)
        content.addView(TextView(this).apply {
            text = "IU TRADER AI"; textSize = 28f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER
        })
        content.addView(TextView(this).apply {
            text = "ANÁLISE VISUAL ASSISTIDA  •  IQ OPTION"; textSize = 12f
            setTextColor(0xFF67E8F9.toInt()); gravity = Gravity.CENTER; setPadding(0, 10, 0, 24)
        })
        permissionStatus = TextView(this).apply {
            textSize = 13f; setTextColor(0xFFD1D5DB.toInt()); gravity = Gravity.CENTER; setPadding(0, 0, 0, 18)
        }
        content.addView(permissionStatus)
        content.addView(actionButton("ABRIR JANELA FLUTUANTE") {
            if (!Settings.canDrawOverlays(this)) {
                waitingForOverlayPermission = true
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else startService(Intent(this, FloatingOverlayService::class.java))
        }, buttonParams())
        content.addView(actionButton("INICIAR CAPTURA DA TELA") {
            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
        }, buttonParams())
        content.addView(actionButton("PARAR TUDO") {
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, FloatingOverlayService::class.java))
            refreshPermissionStatus()
        }, buttonParams())

        section(content, "CALIBRAÇÃO DO GRÁFICO")
        content.addView(TextView(this).apply {
            text = "Ajuste a área que contém somente os candles. Os valores são percentuais da tela capturada."
            textSize = 12f; setTextColor(0xFF9CA3AF.toInt()); setPadding(0, 0, 0, 8)
        })
        val saved = MarketResearchEngine.calibration(this)
        addCalibrationBar(content, "left", "Margem esquerda", (saved.left * 100).toInt(), 0, 45)
        addCalibrationBar(content, "top", "Margem superior", (saved.top * 100).toInt(), 0, 45)
        addCalibrationBar(content, "right", "Margem direita", (saved.right * 100).toInt(), 55, 100)
        addCalibrationBar(content, "bottom", "Margem inferior", (saved.bottom * 100).toInt(), 55, 100)
        val timeframe = Spinner(this)
        timeframe.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, timeframes)
        timeframe.setSelection(timeframes.indexOf(saved.timeframe).coerceAtLeast(0))
        content.addView(TextView(this).apply {
            text = "Período selecionado"; textSize = 13f; setTextColor(0xFFE5E7EB.toInt()); setPadding(0, 10, 0, 4)
        })
        content.addView(timeframe, buttonParams())
        content.addView(actionButton("SALVAR CALIBRAÇÃO") {
            val left = (calibrationBars["left"]!!.progress / 100f).coerceAtMost(0.44f)
            val top = (calibrationBars["top"]!!.progress / 100f).coerceAtMost(0.44f)
            val right = (calibrationBars["right"]!!.progress / 100f).coerceAtLeast(0.56f)
            val bottom = (calibrationBars["bottom"]!!.progress / 100f).coerceAtLeast(0.56f)
            if (right <= left || bottom <= top) {
                historyStatus.text = "Calibração inválida: ajuste as margens."
            } else {
                MarketResearchEngine.saveCalibration(this, left, top, right, bottom, timeframe.selectedItem.toString())
                historyStatus.text = "Calibração salva. Reinicie a captura para aplicar."
            }
        }, buttonParams())

        section(content, "HISTÓRICO E APRENDIZADO")
        historyStatus = TextView(this).apply {
            textSize = 13f; setTextColor(0xFFD1D5DB.toInt()); setPadding(0, 4, 0, 10)
        }
        content.addView(historyStatus)
        content.addView(actionButton("ATUALIZAR HISTÓRICO") { refreshHistory() }, buttonParams())
        content.addView(actionButton("RESETAR CANDLES AO TROCAR DE ATIVO") {
            MarketResearchEngine.resetRollingCandles(this)
            historyStatus.text = "Histórico visual reiniciado. Aguarde a formação de novas velas."
        }, buttonParams())
        val labels = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        labels.addView(actionButton("MARCAR ÚLTIMO SINAL: ACERTO") {
            TechnicalAnalysisEngine.labelLatest(this@MainActivity, true); refreshHistory()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = 5 })
        labels.addView(actionButton("MARCAR: ERRO") {
            TechnicalAnalysisEngine.labelLatest(this@MainActivity, false); refreshHistory()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = 5 })
        content.addView(labels)
        content.addView(TextView(this).apply {
            text = "Marque o resultado somente depois de observar o fechamento do sinal. O modelo adaptativo exige pelo menos 30 sinais rotulados, incluindo acertos e erros. Isso não garante desempenho futuro."
            textSize = 12f; setTextColor(0xFF9CA3AF.toInt()); setPadding(0, 12, 0, 18)
        })
        content.addView(TextView(this).apply {
            text = "A captura depende da autorização do Android. O app não executa cliques nem operações. A leitura atual é visual e estimada; sinais experimentais não são garantia de resultado."
            textSize = 12f; setTextColor(0xFF9CA3AF.toInt()); setPadding(0, 8, 0, 0)
        })
        setContentView(root)
        refreshPermissionStatus()
        refreshHistory()
    }

    private fun section(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title; textSize = 17f; setTextColor(0xFF67E8F9.toInt())
            setPadding(0, 22, 0, 8)
        })
    }

    private fun addCalibrationBar(parent: LinearLayout, key: String, label: String, value: Int, min: Int, max: Int) {
        val caption = TextView(this).apply {
            text = "$label: $value%"; textSize = 13f; setTextColor(0xFFE5E7EB.toInt())
        }
        val bar = SeekBar(this).apply {
            this.max = max
            progress = value.coerceIn(min, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    caption.text = "$label: $progress%"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        calibrationLabels[key] = caption
        calibrationBars[key] = bar
        parent.addView(caption)
        parent.addView(bar)
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlayPermission) {
            waitingForOverlayPermission = false
            if (Settings.canDrawOverlays(this)) startService(Intent(this, FloatingOverlayService::class.java))
        }
        if (::permissionStatus.isInitialized) refreshPermissionStatus()
        if (::historyStatus.isInitialized) refreshHistory()
    }

    private fun refreshPermissionStatus() {
        val overlay = if (Settings.canDrawOverlays(this)) "Janela flutuante: autorizada" else "Janela flutuante: precisa de autorização"
        permissionStatus.text = overlay + "\nCaptura: solicitar ao iniciar cada sessão"
    }

    private fun refreshHistory() {
        if (!::historyStatus.isInitialized) return
        val candles = MarketResearchEngine.loadRollingCandles(this)
        val backtest = if (candles.size >= TechnicalAnalysisEngine.MIN_CANDLES + 1)
            MarketResearchEngine.backtest(candles.takeLast(240)) else null
        val backtestText = backtest?.let {
            "Backtest visual direcional: ${it.trades} sinais • ${String.format("%.1f", it.winRate)}% acerto • ${it.note}"
        } ?: "Backtest: aguardando ${TechnicalAnalysisEngine.MIN_CANDLES + 1} candles visuais."
        historyStatus.text = TechnicalAnalysisEngine.history(this) + "\\n" +
            MarketResearchEngine.modelStatus(this) + "\\n" +
            "Candles visuais concluídos: ${candles.size}" + "\\n" +
            backtestText + "\\n" +
            "Período: " + MarketResearchEngine.calibration(this).timeframe
    }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun buttonParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = 10 }

    @Deprecated("Deprecated API retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        }
    }
}
