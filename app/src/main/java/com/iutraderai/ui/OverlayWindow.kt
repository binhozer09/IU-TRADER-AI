package com.iutraderai.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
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
    private val movementText = TextView(context)
    private val readingText = TextView(context)
    private val confirmText = TextView(context)
    private val signalText = TextView(context)
    private val nextMoveText = TextView(context)
    private val entryResultsText = TextView(context)
    private val statusText = TextView(context)
    private val bodyViews = mutableListOf<android.view.View>()
    private val expandOnlyViews = mutableListOf<android.view.View>()
    private lateinit var btnMin: Button
    private lateinit var btnAutoTrade: Button
    @Volatile private var autoTradeEnabled = false
    private lateinit var titleText: TextView
    private var minimized = false
    @Volatile private var added = false
    @Volatile private var cachedBounds = RectPx(0, 0, 1, 1)
    private var lastBitmap: Bitmap? = null
    private var lastMovementShown: String = ""
    private val markerHandler = Handler(Looper.getMainLooper())
    private var botMarkerView: BotMarkerView? = null
    private var botMarkerLayoutParams: WindowManager.LayoutParams? = null
    private var botMarkerFixedX = 0
    private var botMarkerFixedY = 0
    @Volatile private var botMarkerBounds: RectPx? = null
    @Volatile private var botMarkerFrozenUntilElapsed = 0L
    private var botMarkerGeneration = 0
    private var botMarkerExpiry: Runnable? = null
    private var botMarkerTick: Runnable? = null
    private var progressTemplate: String? = null
    // Tempo real: texto igual não é reatribuído (reatribuir força
    // relayout da janela a cada quadro e atrasa o espelho).
    private val lastTexts = mutableMapOf<TextView, String>()
    private fun setTextIfChanged(view: TextView, value: String) {
        if (lastTexts[view] != value) { lastTexts[view] = value; view.text = value }
    }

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

        // Interruptor único e explícito para habilitar/desabilitar compra automática.
        autoTradeEnabled = context.getSharedPreferences("iu_trader_settings", Context.MODE_PRIVATE)
            .getBoolean("auto_trade_enabled", false)
        btnAutoTrade = Button(context).apply {
            textSize = 12f
            setOnClickListener {
                autoTradeEnabled = !autoTradeEnabled
                context.getSharedPreferences("iu_trader_settings", Context.MODE_PRIVATE)
                    .edit().putBoolean("auto_trade_enabled", autoTradeEnabled).apply()
                renderAutoTradeButton()
                LogStore.log("auto_trade", if (autoTradeEnabled) "compra automática ativada pelo usuário" else "compra automática desativada pelo usuário")
            }
        }
        renderAutoTradeButton()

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
        movementText.apply { text = "Movimento: aguardando leitura"; textSize = 16f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        readingText.apply { text = "Leitura: AGUARDANDO LEITURA"; textSize = 16f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        confirmText.apply { text = "Confirmação: Leitura insuficiente"; textSize = 16f; setTextColor(Color.WHITE); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        signalText.apply { text = "SINAL: AGUARDANDO CONFIRMAÇÃO"; textSize = 17f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD); setPadding(0, dp(8), 0, dp(8)) }
        nextMoveText.apply {
            text = "PRÓXIMO MOVIMENTO: AGUARDAR\nQualidade: aguardando candles"
            textSize = 15f
            setTextColor(0xFFFFD54F.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(10), 0, dp(10))
            setBackgroundColor(0x332A3648)
        }

        entryResultsText.apply {
            text = "ACERTOS: 0   ERROS: 0"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(6), 0, dp(6))
        }

        statusText.setTextColor(0xFFC7D3E8.toInt())
        statusText.textSize = 11.5f
        statusText.maxLines = 4
        statusText.ellipsize = android.text.TextUtils.TruncateAt.END
        statusText.text = "Leitura visual: aguardando quadros da captura…"
        statusText.setPadding(0, dp(6), 0, dp(8))


        val rowTrend = row("\u2197", trendText)
        val rowMovement = row("\u25CE", movementText)
        val rowReading = row("\u25CE", readingText)
        val rowConfirm = row("\u2713", confirmText)
        // Interface simplificada: manter somente o indicador de movimento
        // atual (SUBINDO/DESCENDO ou SUBIDA/DESCIDA BRUSCA).
        // Os textos antigos de leitura, entrada, previsão, qualidade,
        // diagnóstico visual e calibração não fazem parte desta tela.
        bodyViews.add(rowTrend)
        bodyViews.add(rowMovement)
        bodyViews.add(entryResultsText)
        bodyViews.add(nextMoveText)
        expandOnlyViews.add(preview)

        root.addView(tools); root.addView(header)
        root.addView(btnAutoTrade)
        bodyViews.forEach { root.addView(it) }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshCachedBounds() }
        installDrag(header)
    }

    private fun renderAutoTradeButton() {
        if (!::btnAutoTrade.isInitialized) return
        btnAutoTrade.text = if (autoTradeEnabled) "COMPRA AUTOMÁTICA DO BOT: LIGADA" else "COMPRA AUTOMÁTICA DO BOT: DESLIGADA"
        btnAutoTrade.setTextColor(Color.WHITE)
        btnAutoTrade.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (autoTradeEnabled) 0xFF16834A.toInt() else 0xFF465365.toInt())
    }

    fun isAutoTradeEnabled(): Boolean = autoTradeEnabled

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
        clearBotMarker(force = true)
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

    fun isBotMarkerFrozen(): Boolean =
        SystemClock.elapsedRealtime() < botMarkerFrozenUntilElapsed

    fun botMarkerBoundsOnScreen(): RectPx? = botMarkerBounds

    fun startBotEntry(
        signal: com.iutraderai.analysis.TradeSignal,
        yCapture: Int,
        chartRegion: RectPx?,
        durationMs: Long,
        captureWidth: Int,
        captureHeight: Int,
        entryPrice: Double
    ) {
        // Uma entrada já marcada mantém sua linha original até o fim do ciclo.
        // Não permitir que uma nova atualização/reconfirmação reposicione o marcador.
        if (signal == com.iutraderai.analysis.TradeSignal.AGUARDAR ||
            isBotMarkerFrozen() || botMarkerView != null) return
        val label = if (signal == com.iutraderai.analysis.TradeSignal.COMPRA)
            "BOT: COMPRA / SUBIR" else "BOT: VENDA / DESCER"
        progressTemplate = "$label • 30s"
        showBotMarkerAtY(yCapture, chartRegion, durationMs, captureWidth, captureHeight, entryPrice)
        renderProgressCountdown()
    }

    fun showWaitingForEntry() {
        if (isBotMarkerFrozen()) return
        progressTemplate = null
        setTextIfChanged(nextMoveText, "BOT: AGUARDANDO UMA ENTRADA")
        nextMoveText.setTextColor(0xFFFFD54F.toInt())
    }

    fun showBotMarkerAtY(
        yCapture: Int,
        chartRegion: RectPx?,
        durationMs: Long,
        captureWidth: Int,
        captureHeight: Int,
        entryPrice: Double
    ) {
        // O marcador é criado uma única vez por entrada. Nunca recalcular
        // sua posição a partir da faixa móvel enquanto existir uma linha ativa.
        if (isBotMarkerFrozen() || botMarkerView != null ||
            chartRegion == null || captureWidth < 1 || captureHeight < 1) return
        val (screenW, screenH) = screenSize()
        val sx = screenW.toFloat() / captureWidth
        val sy = screenH.toFloat() / captureHeight
        val left = (chartRegion.left * sx).toInt().coerceIn(0, screenW - 1)
        val right = (chartRegion.right * sx).toInt().coerceIn(left + 1, screenW)
        val y = (yCapture * sy).toInt().coerceIn(0, screenH - 1)
        val (segmentLeft, segmentRight) = clipMarkerSegment(left, right, y, screenW)
        val density = context.resources.displayMetrics.density
        val marker = BotMarkerView(context)
        val markerHeight = (34f * density).toInt().coerceAtLeast(24)
        val priceLabel = if (entryPrice.isFinite() && entryPrice > 0.0) {
            java.text.NumberFormat.getNumberInstance(java.util.Locale("pt", "BR")).apply {
                maximumFractionDigits = 8
                minimumFractionDigits = 0
                isGroupingUsed = true
            }.format(entryPrice)
        } else "—"
        marker.setLine(
            0f,
            27f * density,
            (segmentRight - segmentLeft).toFloat(),
            3f * density,
            priceLabel,
            density
        )
        val markerParams = WindowManager.LayoutParams(
            (segmentRight - segmentLeft).coerceAtLeast(40), markerHeight,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = segmentLeft
            this.y = y - marker.lineOffsetPx
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        val generation = ++botMarkerGeneration
        // Congela a posição absoluta do display no instante da entrada.
        // Esta janela é independente do conteúdo rolável do gráfico: depois
        // de adicionada, só o countdown atualiza; X/Y nunca são recalculados
        // a partir dos candles ou da faixa de preço durante os 30 segundos.
        botMarkerView = marker
        botMarkerLayoutParams = markerParams
        botMarkerFixedX = segmentLeft
        botMarkerFixedY = y - marker.lineOffsetPx
        markerParams.x = botMarkerFixedX
        markerParams.y = botMarkerFixedY
        botMarkerFrozenUntilElapsed = SystemClock.elapsedRealtime() + durationMs
        botMarkerBounds = RectPx(chartRegion.left, yCapture - 14, chartRegion.right, yCapture + 14)
        LogStore.log("overlay", "linha roxa congelada na posição da entrada: screenX=$botMarkerFixedX screenY=$botMarkerFixedY (capturaY=$yCapture); não acompanhará o preço")
        try {
            wm.addView(marker, markerParams)
            val expiry = Runnable {
                if (generation == botMarkerGeneration && !isBotMarkerFrozen()) {
                    clearBotMarker(force = true)
                    showWaitingForEntry()
                }
            }
            botMarkerExpiry = expiry
            markerHandler.postDelayed(expiry, durationMs + 350L)
            startMarkerTick(generation)
        } catch (t: Throwable) {
            clearBotMarker(force = true)
            LogStore.logError("overlay", "falha ao exibir linha roxa da entrada", t)
        }
    }

    /** Reposiciona a marca para continuar presa ao preço de entrada quando o gráfico desloca a escala vertical. */
    fun updateBotMarkerAtY(yCapture: Int, chartRegion: RectPx?, captureWidth: Int, captureHeight: Int) {
        if (!isBotMarkerFrozen() || botMarkerView == null || chartRegion == null ||
            captureWidth < 1 || captureHeight < 1) return
        val (_, screenH) = screenSize()
        val sy = screenH.toFloat() / captureHeight
        val y = (yCapture * sy).toInt().coerceIn(0, screenH - 1)
        val params = botMarkerLayoutParams ?: return
        val nextY = y - (botMarkerView?.lineOffsetPx ?: params.height / 2)
        if (kotlin.math.abs(nextY - params.y) < 1) return
        params.y = nextY
        botMarkerFixedY = nextY
        try {
            wm.updateViewLayout(botMarkerView, params)
            botMarkerBounds = RectPx(chartRegion.left, yCapture - 14, chartRegion.right, yCapture + 14)
        } catch (t: Throwable) {
            LogStore.logError("overlay", "falha ao manter linha roxa ancorada ao preço de entrada", t)
        }
    }

    private fun clipMarkerSegment(left: Int, right: Int, y: Int, screenW: Int): Pair<Int, Int> {
        var l = left
        var r = minOf(right, (screenW * 0.865f).toInt())
        val b = cachedBounds
        if (y in b.top..b.bottom && l < b.right + 6 && b.left < r) l = maxOf(l, b.right + 6)
        if (r < l + 40) r = minOf(screenW, l + 40)
        return l to r
    }

    private fun startMarkerTick(generation: Int) {
        botMarkerTick?.let { markerHandler.removeCallbacks(it) }
        val tick = object : Runnable {
            override fun run() {
                if (generation != botMarkerGeneration || !isBotMarkerFrozen()) return
                // A posição X/Y é definida somente no addView() da entrada.
                // Durante os 30s, o tick atualiza exclusivamente o contador:
                // não chama updateViewLayout e não lê novamente a faixa/candles.
                renderProgressCountdown()
                markerHandler.postDelayed(this, 200L)
            }
        }
        botMarkerTick = tick
        markerHandler.postDelayed(tick, 200L)
    }

    private fun remainingSeconds(): Int {
        val ms = botMarkerFrozenUntilElapsed - SystemClock.elapsedRealtime()
        return ((ms + 999L) / 1000L).toInt().coerceIn(0, 30)
    }

    private fun renderProgressCountdown() {
        if (!isBotMarkerFrozen()) return
        val template = progressTemplate ?: return
        val text = Regex("""\b\d{1,2}\s*s\b""").replaceFirst(template, "${remainingSeconds()}s")
        setTextIfChanged(nextMoveText, text)
        nextMoveText.setTextColor(if (template.contains("COMPRA")) 0xFF4CAF50.toInt() else 0xFFF44336.toInt())
    }

    /**
     * Correção final solicitada pelo OCR: reposiciona a linha no nível do
     * preço original calculado no quadro de fechamento e a remove logo depois.
     * Não altera o prazo do contador nem o preço usado no resultado.
     */
    fun finishBotMarkerAtY(
        yCapture: Int,
        chartRegion: RectPx?,
        captureWidth: Int,
        captureHeight: Int
    ) {
        if (botMarkerView == null || chartRegion == null ||
            captureWidth < 1 || captureHeight < 1) return
        val (_, screenH) = screenSize()
        val sy = screenH.toFloat() / captureHeight
        val y = (yCapture * sy).toInt().coerceIn(0, screenH - 1)
        val params = botMarkerLayoutParams ?: return
        params.y = y - (botMarkerView?.lineOffsetPx ?: params.height / 2)
        botMarkerFixedY = params.y
        try {
            wm.updateViewLayout(botMarkerView, params)
            botMarkerBounds = RectPx(chartRegion.left, yCapture - 14, chartRegion.right, yCapture + 14)
            val generation = botMarkerGeneration
            markerHandler.postDelayed({
                if (generation == botMarkerGeneration) {
                    clearBotMarker(force = true)
                    showWaitingForEntry()
                }
            }, 250L)
        } catch (t: Throwable) {
            LogStore.logError("overlay", "falha na correção final da linha roxa pelo OCR", t)
        }
    }

    fun clearBotMarker(force: Boolean = false) {
        if (!force && isBotMarkerFrozen()) return
        botMarkerGeneration++
        botMarkerFrozenUntilElapsed = 0L
        progressTemplate = null
        botMarkerTick?.let { markerHandler.removeCallbacks(it) }
        botMarkerTick = null
        botMarkerExpiry?.let { markerHandler.removeCallbacks(it) }
        botMarkerExpiry = null
        botMarkerView?.let { view ->
            try { if (view.parent != null) wm.removeView(view) } catch (_: Throwable) { }
        }
        botMarkerView = null
        botMarkerLayoutParams = null
        botMarkerFixedX = 0
        botMarkerFixedY = 0
        botMarkerBounds = null
    }

    private class BotMarkerView(context: Context) : View(context) {
        private val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB65CFF.toInt()
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            setShadowLayer(5f, 0f, 0f, 0xFF7B2CBF.toInt())
        }
        private val labelBackground = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xEE21152B.toInt()
            style = android.graphics.Paint.Style.FILL
        }
        private val labelBorder = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB65CFF.toInt()
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1.2f
        }
        private val labelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 11f * context.resources.displayMetrics.density
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        private var x1 = 0f
        private var x2 = 0f
        private var lineY = 0f
        private var label = ""
        var lineOffsetPx: Int = 0
            private set

        fun setLine(left: Float, y: Float, right: Float, width: Float, priceLabel: String, density: Float) {
            x1 = left
            x2 = right
            lineY = y
            linePaint.strokeWidth = width
            label = priceLabel
            lineOffsetPx = y.toInt()
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val padX = 5f * context.resources.displayMetrics.density
            val padY = 2f * context.resources.displayMetrics.density
            val textWidth = labelPaint.measureText(label)
            val labelHeight = labelPaint.fontMetrics.run { bottom - top }
            val left = x1 + 5f * context.resources.displayMetrics.density
            val top = (lineY - labelHeight - 5f * context.resources.displayMetrics.density).coerceAtLeast(0f)
            val right = left + textWidth + padX * 2
            val bottom = top + labelHeight + padY * 2
            val radius = 4f * context.resources.displayMetrics.density
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, labelBackground)
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, labelBorder)
            val baseline = top + padY - labelPaint.fontMetrics.top
            canvas.drawText(label, left + padX, baseline, labelPaint)
            canvas.drawLine(x1, lineY, x2, lineY, linePaint)
        }
    }

    fun setEntryResults(wins: Int, losses: Int) {
        setTextIfChanged(entryResultsText, "ACERTOS: $wins   ERROS: $losses")
        entryResultsText.setTextColor(if (wins >= losses) 0xFF69F0AE.toInt() else 0xFFFF8A80.toInt())
    }

    fun setStatus(text: String) { setTextIfChanged(statusText, text) }

    /**
     * Campos do print, atualizados a cada quadro analisado, em tempo real.
     * Leitura descritiva apenas (sem sinal de entrada): a linha do meio
     * mostra Alta/Baixa/Lateral ou Aguardando leitura; Confirmacao mostra
     * a qualidade da leitura (candles suficientes ou nao).
     */
    /** Publica somente as duas leituras visuais, sem alimentar o sinal de entrada. */
    fun setTrendAndMovement(
        trend: com.iutraderai.analysis.Trend,
        movement: com.iutraderai.analysis.CandleDirection?
    ) {
        val (trendLabel, trendColor) = when (trend) {
            com.iutraderai.analysis.Trend.ALTA -> "TENDÊNCIA VISUAL: ALTA" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.Trend.BAIXA -> "TENDÊNCIA VISUAL: BAIXA" to 0xFFF44336.toInt()
            com.iutraderai.analysis.Trend.LATERAL -> "TENDÊNCIA VISUAL: LATERAL" to 0xFFFFD54F.toInt()
            com.iutraderai.analysis.Trend.INSUFICIENTE -> "TENDÊNCIA VISUAL: AGUARDANDO" to 0xFFFFD54F.toInt()
        }
        val (movementLabel, movementColor) = when (movement) {
            com.iutraderai.analysis.CandleDirection.ALTA -> "MOVIMENTO ATUAL: SUBINDO" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.CandleDirection.BAIXA -> "MOVIMENTO ATUAL: DESCENDO" to 0xFFF44336.toInt()
            com.iutraderai.analysis.CandleDirection.NEUTRO -> "MOVIMENTO ATUAL: SEM MOVIMENTO" to 0xFFFFD54F.toInt()
            null -> "MOVIMENTO ATUAL: OBSERVANDO" to 0xFFFFD54F.toInt()
        }
        setTextIfChanged(trendText, trendLabel)
        trendText.setTextColor(trendColor)
        setTextIfChanged(movementText, movementLabel)
        movementText.setTextColor(movementColor)
    }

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
        signal: com.iutraderai.analysis.TradeSignal = com.iutraderai.analysis.TradeSignal.AGUARDAR,
        signalReason: String = "aguardando impulso brusco",
        currentDirection: com.iutraderai.analysis.CandleDirection? = null,
        movementIsBrusque: Boolean = false
    ) {
        // Substitui o indicador antigo pelo "Movimento atual" do Expert 1.7.
        // A leitura é descritiva e independente do motor de entradas bruscas.
        val (movementLabel, movementColor) = when (currentDirection) {
            com.iutraderai.analysis.CandleDirection.ALTA -> "SUBINDO" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.CandleDirection.BAIXA -> "DESCENDO" to 0xFFF44336.toInt()
            com.iutraderai.analysis.CandleDirection.NEUTRO -> "SEM MOVIMENTO" to 0xFFFFD54F.toInt()
            null -> "AGUARDANDO MOVIMENTO" to 0xFFFFD54F.toInt()
        }
        val movementShown = when {
            movementIsBrusque && currentDirection == com.iutraderai.analysis.CandleDirection.ALTA ->
                "MOVIMENTO ATUAL: SUBIDA BRUSCA"
            movementIsBrusque && currentDirection == com.iutraderai.analysis.CandleDirection.BAIXA ->
                "MOVIMENTO ATUAL: DESCIDA BRUSCA"
            else -> "Movimento atual: $movementLabel"
        }
        if (movementShown != lastMovementShown) {
            lastMovementShown = movementShown
            trendText.text = movementShown
            trendText.setTextColor(movementColor)
        }
        setTextIfChanged(readingText, "")
        setTextIfChanged(confirmText, "Leitura em tempo real · $candleCount candles")
        when (signal) {
            com.iutraderai.analysis.TradeSignal.COMPRA -> {
                setTextIfChanged(signalText, "ENTRADA: COMPRA / SUBIR — QUEDA BRUSCA")
                signalText.setTextColor(0xFF4CAF50.toInt())
            }
            com.iutraderai.analysis.TradeSignal.VENDA -> {
                setTextIfChanged(signalText, "ENTRADA: VENDA / DESCER — ALTA BRUSCA")
                signalText.setTextColor(0xFFF44336.toInt())
            }
            else -> {
                setTextIfChanged(signalText, "ENTRADA: AGUARDANDO — $signalReason")
                signalText.setTextColor(0xFFFFD54F.toInt())
            }
        }
                setTextIfChanged(statusText, "Detector visual: $coloredColumns colunas; " +
            "$rejected segmentos rejeitados em área ${areaW}x${areaH}.")
    }

    /** Previsão independente do próximo movimento, sem executar ordens. */
    fun setNextMove(prediction: com.iutraderai.analysis.NextMovePrediction) {
        if (isBotMarkerFrozen()) return
        if (prediction.blockedByLearning) {
            val direction = if (prediction.direction == com.iutraderai.analysis.NextMove.POSSIVEL_SUBIR) "SUBIR" else "DESCER"
            setTextIfChanged(
                nextMoveText,
                "BOT: PADRÃO BLOQUEADO · ${direction} — DESCARTADO APÓS ERRO (${prediction.alignedSamples}/${prediction.totalSamples})"
            )
            nextMoveText.setTextColor(0xFFFF8A80.toInt())
            return
        }
        when (prediction.direction) {
            com.iutraderai.analysis.NextMove.POSSIVEL_SUBIR -> {
                setTextIfChanged(nextMoveText, "BOT: POSSÍVEL ENTRADA · SUBIR — CONFIRMANDO ${prediction.alignedSamples}/${prediction.totalSamples}")
                nextMoveText.setTextColor(0xFFFFD54F.toInt())
            }
            com.iutraderai.analysis.NextMove.POSSIVEL_DESCER -> {
                setTextIfChanged(nextMoveText, "BOT: POSSÍVEL ENTRADA · DESCER — CONFIRMANDO ${prediction.alignedSamples}/${prediction.totalSamples}")
                nextMoveText.setTextColor(0xFFFFD54F.toInt())
            }
            com.iutraderai.analysis.NextMove.SUBIR -> {
                setTextIfChanged(nextMoveText, "BOT: ENTRADA CONFIRMADA · SUBIR")
                nextMoveText.setTextColor(0xFF4CAF50.toInt())
            }
            com.iutraderai.analysis.NextMove.DESCER -> {
                setTextIfChanged(nextMoveText, "BOT: ENTRADA CONFIRMADA · DESCER")
                nextMoveText.setTextColor(0xFFF44336.toInt())
            }
            com.iutraderai.analysis.NextMove.AGUARDAR -> showWaitingForEntry()
        }
    }

    fun setPreview(bitmap: Bitmap) {
        if (bitmap === lastBitmap) return
        // Previa pequena no canto do cabecalho, preenchendo o espaco.
        preview.setImageBitmap(bitmap)
        val old = lastBitmap
        lastBitmap = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) {
            try { old.recycle() } catch (_: Throwable) { }
        }
    }
}
