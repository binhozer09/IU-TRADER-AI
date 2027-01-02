package com.iutraderai.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.iutraderai.analysis.Backtester
import com.iutraderai.log.LogStore
import com.iutraderai.service.CaptureService

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var historyView: TextView
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LogStore.init(filesDir)
        LogStore.log("app", "IU TRADER AI aberto (offline, sem sinais de entrada)")

        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(0xFF0D1420.toInt())
        }
        fun label(text: String, size: Float = 15f, color: Int = Color.WHITE) = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }
        fun button(text: String, onClick: () -> Unit) = Button(this).apply {
            this.text = text; setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        }

        root.addView(label("IU TRADER AI", 24f))
        root.addView(label(
            "Análise visual do gráfico capturado da tela: candles, tendência, " +
            "EMA, SMA, RSI, MACD, suporte, resistência e Fibonacci. " +
            "Funciona offline e não mostra sinal de entrada.", 13f, 0xFFB9C7DC.toInt()))

        root.addView(button("1) PERMITIR JANELA FLUTUANTE") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            } else Toast.makeText(this, "Janela flutuante já permitida", Toast.LENGTH_SHORT).show()
        })
        root.addView(button("2) PERMITIR LEITURA DA FAIXA (ACESSIBILIDADE)") {
            LogStore.log("acessibilidade", "usuario abriu configuracoes para habilitar leitura do preço por acessibilidade")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Toast.makeText(this, "Nas configurações, selecione IU TRADER AI e ative o serviço para ler o preço da faixa. Isso não envia ordens.", Toast.LENGTH_LONG).show()
        })
        root.addView(label(
            "A leitura do preço exige Acessibilidade ativada. Se a plataforma não expuser o número como texto, o app não inventará uma cotação. A permissão não envia ordens sozinha.",
            12f, 0xFFFFD27A.toInt()))
        root.addView(button("3) INICIAR CAPTURA E ANÁLISE") { startCapture() })
        root.addView(button("PARAR CAPTURA") {
            startService(Intent(this, CaptureService::class.java)
                .setAction(CaptureService.ACTION_STOP))
        })

        root.addView(button("RESETAR PADRÕES APRENDIDOS") {
            AlertDialog.Builder(this)
                .setTitle("Resetar padrões do bot?")
                .setMessage("Todos os padrões coletados de acerto e erro serão apagados. O bot começará a aprender novamente nas próximas operações. Essa ação não apaga o placar de acertos/erros.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("RESETAR") { _, _ ->
                    getSharedPreferences("iu_trader_learning", Context.MODE_PRIVATE)
                        .edit().remove("outcomes").apply()
                    if (CaptureService.running) {
                        startService(Intent(this, CaptureService::class.java)
                            .setAction(CaptureService.ACTION_RESET_LEARNING))
                    }
                    Toast.makeText(this, "Padrões aprendidos apagados. O bot começará a coletar novos padrões.", Toast.LENGTH_LONG).show()
                    LogStore.log("aprendizado", "todos os padrões aprendidos (acertos e erros) foram resetados pelo usuário")
                }
                .show()
        })

        root.addView(button("BACKTESTING DESCRITIVO (histórico da sessão)") {
            val candles = CaptureService.history.all()
            val msg = if (candles.isEmpty())
                "Sem leituras ainda. Inicie a captura sobre o gráfico primeiro."
            else "Leituras na sessão: ${candles.size}. " +
                "O backtesting descritivo roda sobre os candles detectados durante a captura; " +
                "veja o histórico abaixo. Estatística do passado, sem promessa de resultado."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            LogStore.log("backtest", msg)
        })

        status = label("Captura parada.", 14f, 0xFF9BE29B.toInt())
        root.addView(status)
        root.addView(label("Histórico de análises", 16f))
        historyView = label("", 12f, 0xFFD7E3F4.toInt())
        root.addView(historyView)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { handler.removeCallbacks(ticker); super.onPause() }

    private fun refresh() {
        status.text = CaptureService.lastSummary
        val items = CaptureService.history.all().takeLast(15).reversed()
        historyView.text = if (items.isEmpty()) "Nenhuma leitura ainda."
        else items.joinToString("\n\n") { r ->
            "• ${r.candleCount} candles — tendência ${r.trend.name.lowercase()}" +
            (if (r.provisional) " (provisória)" else "") + "\n" + r.summary
        }
    }

    private fun startCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Permita a janela flutuante primeiro (botão 1).", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), 42)
        LogStore.log("captura", "autorização oficial de captura solicitada ao Android")
    }

    @Deprecated("fluxo clássico de resultado")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 42) return
        if (resultCode != RESULT_OK || data == null) {
            LogStore.logError("captura", "autorização de captura negada/cancelada (resultCode=$resultCode)", null)
            Toast.makeText(this, "Captura não autorizada.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, CaptureService::class.java)
            .putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(CaptureService.EXTRA_RESULT_DATA, data)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        Toast.makeText(this, "Captura iniciada. Abra o gráfico (paisagem) da plataforma.", Toast.LENGTH_LONG).show()
    }
}
