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
    private var pendingFullSession = false
    private var capturePermissionPending = false
    private val timeframes = listOf("5s", "15s", "30s", "1m", "5m", "15m", "1h", "4h")
    private val calibrationBars = mutableMapOf<String, SeekBar>()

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

        content.addView(actionButton("INICIAR JANELA FLUTUANTE") { startFullSession() }, buttonParams())
        content.addView(actionButton("CAPTURAR TELA") { requestScreenCapture() }, buttonParams())
        content.addView(actionButton("PARAR TUDO") {
            pendingFullSession = false
            waitingForOverlayPermission = false
            capturePermissionPending = false
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, FloatingOverlayService::class.java))
            permissionStatus.text = "Tudo parado. Toque em Iniciar janela flutuante para começar novamente."
            refreshHistory()
        }, buttonParams())

        section(content, "CALIBRAGEM DO GRÁFICO")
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
            text = "Período selecionado (deve ser igual ao da plataforma)"; textSize = 13f; setTextColor(0xFFE5E7EB.toInt()); setPadding(0, 10, 0, 4)
        })
        content.addView(timeframe, buttonParams())
        content.addView(actionButton("CALIBRAR AUTOMATICAMENTE") {
            val running = getSharedPreferences("capture_runtime", MODE_PRIVATE).getBoolean("running", false)
            if (!running) {
                historyStatus.text = "Inicie CAPTURAR TELA e deixe o gráfico visível. Depois toque em CALIBRAR AUTOMATICAMENTE."
            } else {
                startService(Intent(this, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_AUTO_CALIBRATE))
                historyStatus.text = "Solicitação enviada. Analisando o próximo quadro real da captura..."
            }
        }, buttonParams())
        content.addView(actionButton("SALVAR CALIBRAGEM") {
            val left = (calibrationBars["left"]!!.progress / 100f).coerceAtMost(0.44f)
            val top = (calibrationBars["top"]!!.progress / 100f).coerceAtMost(0.44f)
            val right = (calibrationBars["right"]!!.progress / 100f).coerceAtLeast(0.56f)
            val bottom = (calibrationBars["bottom"]!!.progress / 100f).coerceAtLeast(0.56f)
            if (right <= left || bottom <= top) {
                historyStatus.text = "Calibragem inválida: ajuste as margens."
            } else {
                MarketResearchEngine.saveCalibration(this, left, top, right, bottom, timeframe.selectedItem.toString())
                historyStatus.text = "Calibragem salva. Reinicie a captura para aplicar."
            }
        }, buttonParams())

        section(content, "STATUS DA ANÁLISE")
        historyStatus = TextView(this).apply {
            textSize = 13f; setTextColor(0xFFD1D5DB.toInt()); setPadding(0, 4, 0, 10)
        }
        content.addView(historyStatus)
        content.addView(actionButton("REGISTRAR ACERTO DO ÚLTIMO SINAL") {
            val ok=MarketResearchEngine.labelLatest(this,true)
            historyStatus.text=if(ok)"ACERTO registrado após o vencimento." else
                "Nenhum sinal vencido disponível. Aguarde o período do sinal terminar."
            refreshHistory()
        },buttonParams())
        content.addView(actionButton("REGISTRAR ERRO DO ÚLTIMO SINAL") {
            val ok=MarketResearchEngine.labelLatest(this,false)
            historyStatus.text=if(ok)"ERRO registrado após o vencimento." else
                "Nenhum sinal vencido disponível. Aguarde o período do sinal terminar."
            refreshHistory()
        },buttonParams())
        content.addView(TextView(this).apply {
            text = "INICIAR JANELA FLUTUANTE abre somente a janela de análise. A captura de tela é independente e manual: toque em CAPTURAR TELA quando quiser iniciar ou autorizar a leitura do gráfico. O Android exige autorização a cada sessão. O app não executa operações."
            textSize = 12f; setTextColor(0xFF9CA3AF.toInt()); setPadding(0, 12, 0, 18)
        })
        setContentView(root)
        refreshPermissionStatus()
        refreshHistory()
    }

    private fun startFullSession() {
        if (!Settings.canDrawOverlays(this)) {
            pendingFullSession = true
            waitingForOverlayPermission = true
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startService(Intent(this, FloatingOverlayService::class.java))
        permissionStatus.text = "Janela flutuante iniciada. Para analisar o gráfico, toque separadamente em CAPTURAR TELA."
    }

    private fun requestScreenCapture() {
        if (capturePermissionPending) return
        capturePermissionPending = true
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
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
        calibrationBars[key] = bar
        parent.addView(caption)
        parent.addView(bar)
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlayPermission) {
            waitingForOverlayPermission = false
            if (Settings.canDrawOverlays(this) && pendingFullSession) {
                pendingFullSession = false
                startFullSession()
            } else if (!Settings.canDrawOverlays(this)) {
                pendingFullSession = false
                permissionStatus.text = "Permissão da janela flutuante não concedida."
            }
        }
        if (::permissionStatus.isInitialized && !waitingForOverlayPermission) refreshPermissionStatus()
        if (::historyStatus.isInitialized) refreshHistory()
    }

    private fun refreshPermissionStatus() {
        val overlay = if (Settings.canDrawOverlays(this)) "Janela flutuante: autorizada" else "Janela flutuante: precisa de autorização"
        permissionStatus.text = overlay + "\nCaptura: iniciada somente pelo botão CAPTURAR TELA"
    }

    private fun refreshHistory() {
        if (!::historyStatus.isInitialized) return
        val candles = MarketResearchEngine.loadRollingCandles(this)
        val backtestText = if(candles.size>=TechnicalAnalysisEngine.MIN_CANDLES+1) {
            listOf(1,2,3,5).joinToString("\n"){expiry->
                val bt=MarketResearchEngine.backtest(candles.takeLast(240),expiry)
                if(bt.trades==0)"$expiry candle(s): sem sinais suficientes"
                else "$expiry candle(s): ${bt.trades} sinais • ${String.format("%.1f",bt.winRate)}% acerto"
            }+"\nSimulação visual; não inclui payout, spread ou lucro real."
        } else "Backtest: aguardando ${TechnicalAnalysisEngine.MIN_CANDLES+1} candles visuais."
        historyStatus.text = TechnicalAnalysisEngine.history(this) + "\n" +
            MarketResearchEngine.modelStatus(this) + "\n" +
            "Candles visuais concluídos: ${candles.size}" + "\n" +
            backtestText + "\n" +
            "Período: " + MarketResearchEngine.calibration(this).timeframe + "\\n" +
            CloudAssistEngine.status(this) + "\\n" +
            "Arquitetura híbrida: análise local prioritária; internet complementar."
    }

    private fun actionButton(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun buttonParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = 10 }

    @Deprecated("Deprecated API retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest) {
            capturePermissionPending = false
            if (resultCode == RESULT_OK && data != null) {
                val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
                permissionStatus.text = "Captura iniciada manualmente. Leitura e análise em andamento."
            } else {
                permissionStatus.text = "Captura cancelada. A janela flutuante continua independente."
            }
        }
    }
}
