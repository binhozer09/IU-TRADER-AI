package com.iutraderai.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.iutraderai.analysis.RectPx
import com.iutraderai.log.LogStore

/** Geometria pura (testável): mantém a janela dentro da tela atual. */
object OverlayGeometry {
    fun clamp(x: Int, y: Int, winW: Int, winH: Int, screenW: Int, screenH: Int): Pair<Int, Int> {
        val maxX = (screenW - winW.coerceAtLeast(1)).coerceAtLeast(0)
        // Garante pelo menos o cabeçalho (48px) visível mesmo se a janela
        // for mais alta que a tela em paisagem.
        val maxY = (screenH - 48).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    /** Largura (dp): minimizada ~36% da largura em paisagem, legível. */
    fun widthDp(minimized: Boolean, screenWidthDp: Int): Int =
        if (minimized) (screenWidthDp * 0.36f).toInt().coerceIn(280, 340)
        else (screenWidthDp * 0.42f).toInt().coerceIn(300, 380)
}

/**
 * Janela flutuante arrastável, minimizável e fechável.
 * FLAG_NOT_TOUCH_MODAL: toques fora dela vão para a plataforma.
 * Expõe seus limites em pixels da tela para serem EXCLUÍDOS da análise.
 *
 * Correções para não sumir ao abrir o app de gráfico (rotação p/ paisagem):
 * - posição é grampeada para dentro da tela na orientação atual
 *   (ensureVisible), senão um y válido em retrato fica fora da tela em
 *   paisagem e a janela "some" sem ter fechado;
 * - show/hide/updateViewLayout com try/catch + log do motivo, para uma
 *   falha do WindowManager não derrubar o processo;
 * - limites em cache atualizados na thread principal (a thread de captura
 *   não toca nas Views).
 */
class OverlayWindow(
    private val context: Context,
    private val onClose: () -> Unit,
    private val onCalibrate: () -> Unit = {}
) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val preview = ImageView(context)
    private val trendText = TextView(context)
    private val readingText = TextView(context)
    private val confirmText = TextView(context)
    private val nextMoveText = TextView(context)
    private val statusText = TextView(context)
    private val bodyViews = mutableListOf<android.view.View>()
    private val expandOnlyViews = mutableListOf<android.view.View>()
    private lateinit var btnMin: Button
    private lateinit var btnCalibrate: Button
    @Volatile private var calibrationHoldUntil = 0L
    private var calibrationToken = 0
    private lateinit var titleText: TextView
    private var minimized = false
    @Volatile private var added = false
    @Volatile private var cachedBounds = RectPx(0, 0, 1, 1)
    private var lastBitmap: Bitmap? = null
    private var signalToken = 0

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 120 }

    init {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        // Visual igual ao print do usuario: fundo azul-marinho escuro,
        // borda verde-azulada, cantos bem arredondados.
        root.background = GradientDrawable().apply {
            setColor(0xF20A1626.toInt()); cornerRadius = dp(24).toFloat()
            setStroke(dp(2), 0xFF00C2A8.toInt())
        }
        root.setPadding(dp(16), dp(12), dp(16), dp(14))
        // Largura fixa: sem isso o texto longo estica a janela e ela cobre
        // o grafico (print dele: ~67% da largura em paisagem).
        params.width = dp(OverlayGeometry.widthDp(false, screenWidthDp()))

        fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }

        // Cabecalho: titulo + ANALISANDO a esquerda, previa no canto direito.
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleText = text("IU TRADER AI", 21f, Color.WHITE, true)
        titleCol.addView(titleText)
        titleCol.addView(text("\u25CF ANALISANDO", 13f, 0xFF00E676.toInt(), true))
        preview.scaleType = ImageView.ScaleType.CENTER_CROP
        preview.setBackgroundColor(Color.BLACK)
        preview.layoutParams = LinearLayout.LayoutParams(dp(84), dp(52))
        header.addView(titleCol); header.addView(preview)

        // Botoes discretos minimizar/fechar no topo.
        val tools = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        btnMin = Button(context).apply {
            text = "\u2014"; textSize = 11f; setOnClickListener { toggleMinimize() }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(28))
        }
        val btnClose = Button(context).apply {
            text = "\u2715"; textSize = 11f; setOnClickListener {
                LogStore.log("overlay", "botao fechar tocado pelo usuario")
                onClose()
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(28))
        }
        tools.addView(btnMin); tools.addView(btnClose)

        fun row(icon: String, value: TextView): LinearLayout {
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(7), 0, dp(7))
            }
            r.addView(text(icon, 17f, 0xFF00E5C0.toInt(), true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            value.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            r.addView(value)
            return r
        }

        trendText.apply { text = "Tendência: Em avaliação"; textSize = 16f; setTextColor(Color.WHITE); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        readingText.apply { text = "Leitura: AGUARDANDO LEITURA"; textSize = 16f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        confirmText.apply { text = "Confirmação: Leitura insuficiente"; textSize = 16f; setTextColor(Color.WHITE); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        nextMoveText.apply {
            text = "ANALISANDO O GRÁFICO\nValidação silenciosa em andamento. O sinal aparece após nova confirmação."
            textSize = 15f
            setTextColor(0xFFFFD54F.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(10), 0, dp(10))
            setBackgroundColor(0x332A3648)
        }

        statusText.setTextColor(0xFFC7D3E8.toInt())
        statusText.textSize = 11.5f
        statusText.maxLines = 4
        statusText.ellipsize = android.text.TextUtils.TruncateAt.END
        statusText.text = "Leitura visual: aguardando quadros da captura…"
        statusText.setPadding(0, dp(6), 0, dp(8))

        val divider = android.view.View(context).apply {
            setBackgroundColor(0xFF00C2A8.toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        }
        btnCalibrate = Button(context).apply {
            text = "CALIBRAR AUTOMATICAMENTE"; textSize = 14f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFF2A3648.toInt()); cornerRadius = dp(22).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44))
                .apply { topMargin = dp(10) }
            isClickable = true
            setOnClickListener {
                LogStore.log("overlay", "botao CALIBRAR AUTOMATICAMENTE tocado")
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                showCalibrating(auto = false)
                onCalibrate()
            }
        }

        val rowTrend = row("\u2197", trendText)
        val rowReading = row("\u25CE", readingText)
        val rowConfirm = row("\u2713", confirmText)
        bodyViews.addAll(listOf(rowTrend, rowReading, rowConfirm, nextMoveText, statusText, divider, btnCalibrate))
        // Minimizada continua mostrando Tendencia/Leitura/Confirmacao em
        // tempo real (pedido dele); so somem previa, detalhe e calibrar.
        expandOnlyViews.addAll(listOf(preview, nextMoveText, statusText, divider, btnCalibrate))

        root.addView(tools); root.addView(header)
        bodyViews.forEach { root.addView(it) }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshCachedBounds() }
        installDrag(header)
    }

    private fun installDrag(handle: android.view.View) {
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f
        handle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x; startY = params.y
                    touchX = e.rawX; touchY = e.rawY; true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (e.rawX - touchX).toInt()
                    params.y = startY + (e.rawY - touchY).toInt()
                    clampToScreen()
                    updateLayout("arrastar")
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ensureVisible("fim do arrasto"); true
                }
                else -> false
            }
        }
    }

    private fun screenSize(): Pair<Int, Int> {
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                val b = wm.maximumWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val p = Point()
                @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(p)
                p.x to p.y
            }
        } catch (t: Throwable) {
            val m = context.resources.displayMetrics
            m.widthPixels to m.heightPixels
        }
    }

    private fun clampToScreen() {
        val (sw, sh) = screenSize()
        val winW = if (root.width > 0) root.width else 260
        val winH = if (root.height > 0) root.height else 220
        val (cx, cy) = OverlayGeometry.clamp(params.x, params.y, winW, winH, sw, sh)
        params.x = cx; params.y = cy
    }

    private fun updateLayout(reason: String) {
        if (!added) return
        try {
            wm.updateViewLayout(root, params)
            refreshCachedBounds()
        } catch (t: Throwable) {
            // View removida pelo sistema: marca para a vigia reexibir.
            added = false
            LogStore.logError("overlay", "updateViewLayout falhou ($reason); janela sera reexibida pela vigia", t)
        }
    }

    /** Reposiciona dentro da tela atual (chamar apos rotacao/troca de app). */
    fun ensureVisible(reason: String) {
        if (!added) return
        // Largura acompanha a orientacao atual (paisagem = fracao dela).
        val density = context.resources.displayMetrics.density
        val newWidth = (OverlayGeometry.widthDp(minimized, screenWidthDp()) * density).toInt()
        if (params.width != newWidth) { params.width = newWidth; updateLayout(reason) }
        val oldX = params.x; val oldY = params.y
        clampToScreen()
        if (params.x != oldX || params.y != oldY) {
            LogStore.log("overlay", "reposicionada para dentro da tela ($reason): ($oldX,$oldY) -> (${params.x},${params.y}) tela=${screenSize()}")
            updateLayout(reason)
        } else {
            refreshCachedBounds()
        }
    }

    fun isAttached(): Boolean = added && root.isAttachedToWindow

    fun show(): Boolean {
        if (added && root.isAttachedToWindow) return true
        return try {
            clampToScreen()
            if (root.parent != null) {
                try { wm.removeViewImmediate(root) } catch (_: Throwable) { }
            }
            wm.addView(root, params); added = true
            LogStore.log("overlay", "janela flutuante exibida em (${params.x},${params.y}) tela=${screenSize()}")
            root.post { refreshCachedBounds() }
            true
        } catch (t: Throwable) {
            added = false
            LogStore.logError("overlay", "falha ao exibir janela flutuante (permissao de sobreposicao?)", t)
            false
        }
    }

    fun hide(reason: String) {
        if (!added) return
        LogStore.log("overlay", "removendo janela flutuante: $reason")
        try { wm.removeView(root) } catch (t: Throwable) {
            LogStore.logError("overlay", "falha ao remover janela ($reason)", t)
        }
        added = false
    }

    private fun screenWidthDp(): Int {
        val (sw, _) = screenSize()
        return (sw / context.resources.displayMetrics.density).toInt()
    }

    private fun toggleMinimize() {
        minimized = !minimized
        // Compacta mas legivel: mantem as 3 linhas em tempo real.
        expandOnlyViews.forEach {
            it.visibility = if (minimized) android.view.View.GONE else android.view.View.VISIBLE
        }
        val density = context.resources.displayMetrics.density
        params.width = (OverlayGeometry.widthDp(minimized, screenWidthDp()) * density).toInt()
        titleText.textSize = if (minimized) 16f else 21f
        trendText.textSize = if (minimized) 15f else 16f
        readingText.textSize = if (minimized) 15f else 16f
        confirmText.textSize = if (minimized) 15f else 16f
        btnMin.text = if (minimized) "\u2922" else "\u2014"
        LogStore.log("overlay", if (minimized) "minimizada compacta (tendencia/leitura/confirmacao visiveis)" else "expandida")
        updateLayout("minimizar/restaurar")
        root.post { ensureVisible("minimizar/restaurar") }
    }

    private fun refreshCachedBounds() {
        try {
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            val w = if (root.width > 0) root.width else 260
            val h = if (root.height > 0) root.height else 220
            cachedBounds = RectPx(loc[0] - 4, loc[1] - 4, loc[0] + w + 4, loc[1] + h + 4)
        } catch (_: Throwable) { }
    }

    /** Limites atuais na tela (cache da thread principal). */
    fun boundsOnScreen(): RectPx = cachedBounds

    /**
     * Feedback visivel imediato da calibragem (manual ou automatica):
     * o proprio botao muda para CALIBRANDO... e a linha de status avisa,
     * sem botao novo nem mudanca de layout. A mensagem fica segurada
     * alguns segundos para o quadro seguinte nao apagar na hora.
     */
    fun showCalibrating(auto: Boolean) {
        val token = ++calibrationToken
        calibrationHoldUntil = System.currentTimeMillis() + 4_000
        btnCalibrate.text = "CALIBRANDO\u2026"
        btnCalibrate.isEnabled = false
        statusText.text = if (auto)
            "Mudança de gráfico detectada: calibrando automaticamente\u2026"
        else "Calibrando automaticamente\u2026 detectando a região do gráfico."
        // Se nenhum quadro chegar (tela estatica), restaura o botao.
        root.postDelayed({
            if (calibrationToken == token && !btnCalibrate.isEnabled) {
                btnCalibrate.text = "CALIBRAR AUTOMATICAMENTE"
                btnCalibrate.isEnabled = true
            }
        }, 4_500)
    }

    /** Resultado da recalibragem na linha de status existente. */
    fun showCalibrationDone(candleCount: Int, regionText: String, auto: Boolean) {
        val token = ++calibrationToken
        calibrationHoldUntil = System.currentTimeMillis() + 4_000
        btnCalibrate.text = "CALIBRADO \u2713"
        btnCalibrate.isEnabled = true
        statusText.text = (if (auto) "Recalibrado sozinho (mudança de gráfico): "
            else "Calibrado: ") + "$candleCount candles, região $regionText."
        root.postDelayed({
            if (calibrationToken == token) btnCalibrate.text = "CALIBRAR AUTOMATICAMENTE"
        }, 2_500)
    }

    fun setStatus(text: String) {
        if (System.currentTimeMillis() < calibrationHoldUntil) return
        statusText.text = text
    }

    /**
     * Campos do print, atualizados a cada quadro analisado, em tempo real.
     * Leitura descritiva apenas (sem sinal de entrada): a linha do meio
     * mostra Alta/Baixa/Lateral ou Aguardando leitura; Confirmacao mostra
     * a qualidade da leitura (candles suficientes ou nao).
     */
    fun setReading(
        trend: com.iutraderai.analysis.Trend,
        provisional: Boolean,
        candleCount: Int,
        coloredColumns: Int,
        rejected: Int,
        areaW: Int,
        areaH: Int,
        strength: com.iutraderai.analysis.TrendStrength = com.iutraderai.analysis.TrendStrength.INDEFINIDA,
        votes: com.iutraderai.analysis.ConfluenceVotes? = null,
        confidence: Double = -1.0,
        detail: String = ""
    ) {
        val (trendLabel, color) = when (trend) {
            com.iutraderai.analysis.Trend.ALTA -> "Alta" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.Trend.BAIXA -> "Baixa" to 0xFFF44336.toInt()
            com.iutraderai.analysis.Trend.LATERAL -> "Lateral" to 0xFFFFD54F.toInt()
            com.iutraderai.analysis.Trend.INSUFICIENTE -> "Em avaliação" to Color.WHITE
        }
        val strengthLabel = when (strength) {
            com.iutraderai.analysis.TrendStrength.FORTE -> " forte"
            com.iutraderai.analysis.TrendStrength.MODERADA -> " moderada"
            com.iutraderai.analysis.TrendStrength.FRACA -> " fraca"
            com.iutraderai.analysis.TrendStrength.INDEFINIDA -> ""
        }
        trendText.text = "Tendência: $trendLabel$strengthLabel" + if (provisional && candleCount >= 3) " (provisória)" else ""
        trendText.setTextColor(color)
        if (trend == com.iutraderai.analysis.Trend.INSUFICIENTE) {
            readingText.text = "Leitura: AGUARDANDO LEITURA"
            readingText.setTextColor(0xFFFFD54F.toInt())
        } else {
            readingText.text = "Leitura: ${trendLabel.uppercase()} EM TEMPO REAL"
            readingText.setTextColor(color)
        }
        // Mesma linha de sempre: a confiança calibrada da leitura só
        // refina a qualidade mostrada, sem campo novo na tela.
        val quality = when {
            candleCount >= 5 && (confidence < 0 || confidence >= 0.45) -> "Leitura suficiente"
            candleCount >= 3 -> "Leitura provisória"
            else -> "Leitura insuficiente"
        }
        val confidenceLabel = when {
            confidence < 0 -> ""
            confidence >= 0.68 -> " • confiança alta"
            confidence >= 0.45 -> " • confiança média"
            else -> " • confiança baixa"
        }
        confirmText.text = "Confirmação: $quality ($candleCount candles)" +
            (votes?.let { " • ${it.alta} alta / ${it.baixa} baixa / ${it.lateral} lateral" } ?: "") +
            confidenceLabel
        if (System.currentTimeMillis() >= calibrationHoldUntil) {
            statusText.text = "Leitura visual: $candleCount candles válidos; " +
                "$coloredColumns colunas coloridas, $rejected segmentos rejeitados " +
                "em área ${areaW}x${areaH}." +
                if (detail.isEmpty()) "" else " $detail."
        }
    }

    /** Mostra somente um sinal já validado; ele nunca fica disponível indefinidamente. */
    fun setNextMove(prediction: com.iutraderai.analysis.NextMovePrediction) {
        val token = ++signalToken
        val (label, color) = when (prediction.direction) {
            com.iutraderai.analysis.NextMove.SUBIR -> "SINAL: COMPRAR / SUBIR" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.NextMove.DESCER -> "SINAL: VENDER / DESCER" to 0xFFF44336.toInt()
            com.iutraderai.analysis.NextMove.AGUARDAR -> "PRÓXIMO MOVIMENTO: AGUARDAR" to 0xFFFFD54F.toInt()
        }
        nextMoveText.text = label + "\nQualidade dos sinais: ${prediction.quality}/100\n" +
            prediction.reasons.joinToString(" • ") + "\n" + prediction.detail
        nextMoveText.setTextColor(color)
        root.postDelayed({ if (signalToken == token) clearNextMove() }, 3_000L)
    }

    /** Limpa o sinal expirado sem alterar a leitura descritiva do gráfico. */
    fun clearNextMove() {
        signalToken++
        nextMoveText.text = "PRÓXIMO MOVIMENTO: AGUARDAR\nAguardando nova validação silenciosa."
        nextMoveText.setTextColor(0xFFFFD54F.toInt())
    }

    fun setPreview(bitmap: Bitmap) {
        // Previa pequena no canto do cabecalho, preenchendo o espaco.
        preview.setImageBitmap(bitmap)
        val old = lastBitmap
        lastBitmap = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) {
            try { old.recycle() } catch (_: Throwable) { }
        }
    }
}
