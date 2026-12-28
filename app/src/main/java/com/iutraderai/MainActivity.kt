package com.iutraderai

import android.app.Activity
import android.content.Intent
import android.content.ClipboardManager
import android.content.ClipData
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
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    companion object { @Volatile private var crashHandlerInstalled = false }
    private val captureRequest = 4102
    private lateinit var permissionStatus: TextView
    private lateinit var historyStatus: TextView
    private lateinit var logsButton: Button
    private var generatedLogs: String? = null
    private var waitingForOverlayPermission = false
    private var pendingFullSession = false
    private var capturePermissionPending = false
    private val timeframes = listOf("5s", "15s", "30s", "1m", "5m", "15m", "1h", "4h")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogging()
        DiagnosticEngine.record(this, "app_opened", timeframe = MarketResearchEngine.calibration(this).timeframe)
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
            DiagnosticEngine.record(this, "stop_all_requested")
            stopService(Intent(this, ScreenCaptureService::class.java))
            stopService(Intent(this, FloatingOverlayService::class.java))
            permissionStatus.text = "Tudo parado. Toque em Iniciar janela flutuante para começar novamente."
            refreshHistory()
        }, buttonParams())

        logsButton = actionButton("GERAR LOGS") { handleLogsButton() }
        content.addView(logsButton, buttonParams())

        section(content, "PERÍODO DO GRÁFICO")
        val saved = MarketResearchEngine.calibration(this)
        val timeframe = Spinner(this)
        timeframe.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, timeframes)
        timeframe.setSelection(timeframes.indexOf(saved.timeframe).coerceAtLeast(0))
        content.addView(TextView(this).apply {
            text = "Selecione o mesmo período exibido na plataforma."
            textSize = 12f; setTextColor(0xFF9CA3AF.toInt()); setPadding(0, 0, 0, 8)
        })
        content.addView(timeframe, buttonParams())
        content.addView(actionButton("SALVAR PERÍODO") {
            val current = MarketResearchEngine.calibration(this)
            DiagnosticEngine.record(this, "timeframe_save_requested", timeframe = timeframe.selectedItem.toString())
            MarketResearchEngine.saveCalibration(this, current.left, current.top, current.right, current.bottom, timeframe.selectedItem.toString())
            historyStatus.text = "Período salvo. A região do gráfico continua sendo detectada pelo calibrador automático."
            refreshHistory()
        }, buttonParams())

        section(content, "STATUS DA ANÁLISE")
        historyStatus = TextView(this).apply {
            textSize = 13f; setTextColor(0xFFD1D5DB.toInt()); setPadding(0, 4, 0, 10)
        }
        content.addView(historyStatus)
        content.addView(actionButton("REGISTRAR ACERTO DO ÚLTIMO SINAL") {
            DiagnosticEngine.record(this, "last_signal_marked_win")
            val ok=MarketResearchEngine.labelLatest(this,true)
            historyStatus.text=if(ok)"ACERTO registrado após o vencimento." else
                "Nenhum sinal vencido disponível. Aguarde o período do sinal terminar."
            refreshHistory()
        },buttonParams())
        content.addView(actionButton("REGISTRAR ERRO DO ÚLTIMO SINAL") {
            DiagnosticEngine.record(this, "last_signal_marked_loss")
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

    private fun installCrashLogging() {
        synchronized(MainActivity::class.java) {
            if (crashHandlerInstalled) return
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching {
                    DiagnosticEngine.record(applicationContext, "uncaught_exception", "error",
                        errorType = error.javaClass.simpleName, errorCode = thread.name,
                        message = error.stackTraceToString(), forceFlush = true)
                }
                previous?.uncaughtException(thread, error)
            }
            crashHandlerInstalled = true
        }
    }

    private fun handleLogsButton() {
        if (generatedLogs == null) {
            DiagnosticEngine.record(this, "logs_generated", confirmation = "Relatório local preparado")
            generatedLogs = DiagnosticEngine.generateReport(this)
            logsButton.text = "COPIAR LOGS"
            Toast.makeText(this, "Logs gerados. Toque novamente para copiar.", Toast.LENGTH_SHORT).show()
        } else {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("IU TRADER AI — Logs", generatedLogs))
            DiagnosticEngine.record(this, "logs_copied", confirmation = "Relatório copiado para a área de transferência")
            generatedLogs = null
            logsButton.text = "GERAR LOGS"
            Toast.makeText(this, "Logs copiados. Você já pode gerar novamente.", Toast.LENGTH_LONG).show()
        }
    }

    private fun startFullSession() {
        if (!Settings.canDrawOverlays(this)) {
            pendingFullSession = true
            waitingForOverlayPermission = true
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        startService(Intent(this, FloatingOverlayService::class.java))
        DiagnosticEngine.record(this, "floating_window_started")
        permissionStatus.text = "Janela flutuante iniciada. Para analisar o gráfico, toque separadamente em CAPTURAR TELA."
    }

    private fun requestScreenCapture() {
        DiagnosticEngine.record(this, "capture_permission_requested")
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
            "Análise 100% local: nenhuma conexão online é utilizada."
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
                DiagnosticEngine.record(this, "capture_permission_granted")
                val serviceIntent = Intent(this, ScreenCaptureService::class.java).apply {
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
                }
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
                permissionStatus.text = "Captura iniciada manualmente. Leitura e análise em andamento."
            } else {
                DiagnosticEngine.record(this, "capture_permission_denied", "warning")
                permissionStatus.text = "Captura cancelada. A janela flutuante continua independente."
            }
        }
    }
}
