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
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.iutraderai.analysis.RectPx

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
    private val nextMoveText = TextView(context)
    private val detailText = TextView(context)
    private val indicatorsText = TextView(context)
    private val accuracyText = TextView(context)
    private val bodyViews = mutableListOf<android.view.View>()
    private val expandOnlyViews = mutableListOf<android.view.View>()
    private lateinit var btnMin: Button
    private lateinit var titleText: TextView
    private var minimized = false
    @Volatile private var added = false
    @Volatile private var cachedBounds = RectPx(0, 0, 1, 1)
    private var lastBitmap: Bitmap? = null
    private var signalToken = 0
    @Volatile private var cycleMessageUntil = 0L
    private val markerHandler = Handler(Looper.getMainLooper())
    private var botMarkerView: BotMarkerView? = null
    @Volatile private var botMarkerBounds: RectPx? = null
    private var botMarkerExpiry: Runnable? = null
    // TRAVA da linha roxa (1.22): uma vez desenhada no Y absoluto da
    // compra, NADA reposiciona, apaga-redesenha ou reinicia o prazo
    // até expirar — nem novo ciclo, nem recalibragem/mudança de cena
    // (apertar botão na plataforma muda a cena, reseta o ciclo e um
    // novo início tentava redesenhar em outro Y: era o pulo), nem
    // clearBotMarker comum. Só hide() (fechar tudo) força a remoção.
    @Volatile private var botMarkerFrozenUntilElapsed = 0L
    private var botMarkerGeneration = 0
    private var botMarkerFrozenLeft = 0
    private var botMarkerFrozenY = 0
    private var botMarkerFrozenRight = 0
    private var botMarkerTick: Runnable? = null
    private var botMarkerParams: WindowManager.LayoutParams? = null
    private var botMarkerHeightPx = 0
    private var progressTemplate: String? = null

    fun isBotMarkerFrozen(): Boolean =
        SystemClock.elapsedRealtime() < botMarkerFrozenUntilElapsed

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
        // 1.35 (só aparência): fundo preto, borda roxa neon e
        // cartões coloridos, como a imagem de referência dele.
        root.background = GradientDrawable().apply {
            setColor(0xF5050510.toInt()); cornerRadius = dp(22).toFloat()
            setStroke(dp(2), 0xFF9D4DFF.toInt())
        }
        root.setPadding(dp(12), dp(8), dp(12), dp(12))
        // Largura fixa: sem isso o texto longo estica a janela e ela cobre
        // o grafico (print dele: ~67% da largura em paisagem).
        params.width = dp(OverlayGeometry.widthDp(false, screenWidthDp()))

        fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
            text = t; textSize = size; setTextColor(color)
            if (bold) setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
        }

        fun card(view: android.view.View, fill: Int, stroke: Int): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(fill); cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), stroke)
                }
                setPadding(dp(10), dp(4), dp(10), dp(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
                addView(view)
            }

        // Cabecalho: titulo + ANALISANDO a esquerda, previa no canto direito.
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleText = text("IU TRADER AI", 22f, Color.WHITE, true).apply { setTypeface(android.graphics.Typeface.DEFAULT_BOLD, android.graphics.Typeface.ITALIC) }
        titleCol.addView(titleText)
        titleCol.addView(text("\u25CF ANALISANDO", 13f, 0xFFB65CFF.toInt(), true))
        preview.scaleType = ImageView.ScaleType.CENTER_CROP
        preview.background = GradientDrawable().apply {
            setColor(Color.BLACK); cornerRadius = dp(10).toFloat()
            setStroke(dp(1), 0xFF9D4DFF.toInt())
        }
        preview.layoutParams = LinearLayout.LayoutParams(dp(84), dp(52))
        header.addView(titleCol); header.addView(preview)

        // Botoes discretos minimizar/fechar no topo.
        val tools = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        btnMin = Button(context).apply {
            text = "\u2014"; textSize = 11f; setTextColor(0xFFB65CFF.toInt())
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { toggleMinimize() }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(28))
        }
        val btnClose = Button(context).apply {
            text = "\u2715"; textSize = 11f; setTextColor(0xFFB65CFF.toInt())
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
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
            r.addView(text(icon, 17f, 0xFF4FC3F7.toInt(), true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            value.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            r.addView(value)
            return r
        }

        trendText.apply { text = "Tendência: Em avaliação"; textSize = 16f; setTextColor(Color.WHITE); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        readingText.apply { text = "Leitura: AGUARDANDO LEITURA"; textSize = 16f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD) }
        nextMoveText.apply {
            text = "ANALISANDO O GRÁFICO\nValidação silenciosa em andamento. O sinal aparece após nova confirmação."
            textSize = 15f
            setTextColor(0xFFFFD54F.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(10), 0, dp(10))
        }

        // Mantém Tendência e Leitura em tempo real; remove confirmação,
        // detalhes técnicos e botão de calibragem.
        bodyViews.add(card(row("↗", trendText), 0xE6051A33.toInt(), 0xFF1E88E5.toInt()))
        bodyViews.add(card(row("◎", readingText), 0xE6052410.toInt(), 0xFF00C853.toInt()))
        indicatorsText.apply {
            text = "Indicadores: aguardando"; textSize = 13f
            setTextColor(0xFFE1F5FE.toInt())
            setPadding(dp(34), dp(2), 0, dp(6))
        }
        bodyViews.add(card(indicatorsText, 0xE6051A33.toInt(), 0xFF7C4DFF.toInt()))
        detailText.apply {
            text = "Detalhe: aguardando"; textSize = 13f
            setTextColor(0xFFB0BEC5.toInt())
            setPadding(dp(34), dp(2), 0, dp(6))
        }
        bodyViews.add(card(detailText, 0xE62A1A05.toInt(), 0xFFFF9100.toInt()))
        bodyViews.add(card(nextMoveText, 0xE605222A.toInt(), 0xFF00B8D4.toInt()))
        accuracyText.apply {
            text = "BOT  •  Acertos: 0   Erros: 0"
            textSize = 14f
            setTextColor(0xFFE0F2F1.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(8), 0, dp(2))
        }
        bodyViews.add(card(accuracyText, 0xE61A0A2E.toInt(), 0xFF9D4DFF.toInt()))
        expandOnlyViews.add(preview)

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
            root.post { refreshCachedBounds() }
            true
        } catch (t: Throwable) {
            added = false
            false
        }
    }

    fun hide(reason: String) {
        clearBotMarker(force = true)
        if (!added) return
        try { wm.removeView(root) } catch (t: Throwable) {
        }
        added = false
    }

    private fun screenWidthDp(): Int {
        val (sw, _) = screenSize()
        return (sw / context.resources.displayMetrics.density).toInt()
    }

    private fun toggleMinimize() {
        minimized = !minimized
        // A mensagem principal permanece visível também na janela minimizada.
        expandOnlyViews.forEach {
            it.visibility = if (minimized) android.view.View.GONE else android.view.View.VISIBLE
        }
        val density = context.resources.displayMetrics.density
        params.width = (OverlayGeometry.widthDp(minimized, screenWidthDp()) * density).toInt()
        titleText.textSize = if (minimized) 16f else 21f
        btnMin.text = if (minimized) "\u2922" else "\u2014"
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

    /** Retângulo do marcador em coordenadas da tela, para excluir da captura. */
    fun botMarkerBoundsOnScreen(): RectPx? = botMarkerBounds

    /**
     * Desenha a linha roxa no Y ABSOLUTO da tela capturado no instante
     * da compra e congela esse pixel por [durationMs]. Enquanto
     * congelada, qualquer chamada nova é ignorada por completo: não
     * muda o Y, não muda esquerda/direita, não reinicia o prazo.
     */
    fun showBotMarkerAtY(
        yCapture: Int,
        chartRegion: RectPx?,
        durationMs: Long,
        captureWidth: Int,
        captureHeight: Int
    ) {
        if (isBotMarkerFrozen()) return
        if (chartRegion == null || captureWidth < 1 || captureHeight < 1) return
        // Tamanho REAL da tela (inclui barras/cutout), igual ao da
        // captura. displayMetrics exclui barra de navegação e muda
        // quando as barras aparecem/somem: escalar por ele deslocava
        // a linha ao tocar na plataforma.
        val (screenW, screenH) = screenSize()
        val sx = screenW.toFloat() / captureWidth.toFloat()
        val sy = screenH.toFloat() / captureHeight.toFloat()
        val left = (chartRegion.left * sx).toInt().coerceIn(0, screenW - 1)
        val right = (chartRegion.right * sx).toInt().coerceIn(left + 1, screenW)
        val y = (yCapture * sy).toInt().coerceIn(0, screenH - 1)
        // Exclusão da captura em coordenadas da CAPTURA (não da tela),
        // faixa fina com folga pro brilho/sombra da linha: a análise
        // ignora só esses pixels, sem perder candle nenhum.
        val halfCap = 14
        val captureBand = RectPx(chartRegion.left, yCapture - halfCap,
            chartRegion.right, yCapture + halfCap)
        showFrozenMarker(left, y, right, durationMs, captureBand)
    }

    /** Compatibilidade: mesma trava, Y absoluto calculado uma única vez. */
    fun showBotMarker(
        anchorPrice: Double,
        chartRegion: RectPx?,
        durationMs: Long = 30_000L,
        captureWidth: Int,
        captureHeight: Int
    ) {
        if (isBotMarkerFrozen()) return
        if (chartRegion == null || !anchorPrice.isFinite() || chartRegion.height < 2 ||
            captureWidth < 1 || captureHeight < 1) return
        val yCapture = (chartRegion.bottom - 1 - anchorPrice.coerceIn(0.0, 1.0) *
            (chartRegion.height - 1)).toInt()
        showBotMarkerAtY(yCapture, chartRegion, durationMs, captureWidth, captureHeight)
    }

    /**
     * Janela PRÓPRIA só da linha (1.24): fina, largura da tela,
     * gravity TOP|START, x=0, y=pixel absoluto congelado na compra.
     * Adicionada UMA vez e nunca mais tocada durante os 30s: sem
     * updateViewLayout, sem remover/reanexar, sem redesenhar — não
     * existe caminho pra ela pular. Só é removida ao expirar.
     */
    /**
     * Recorte do segmento (1.26): só sobre o gráfico. Não passa por
     * cima da janelinha do app (se o Y cruza a janela, começa depois
     * dela) nem do painel/botões da direita (teto em 86,5% da tela).
     */
    private fun clipMarkerSegment(left: Int, right: Int, y: Int, screenW: Int): Pair<Int, Int> {
        var l = left
        var r = minOf(right, (screenW * 0.865f).toInt())
        val b = cachedBounds
        if (y in b.top..b.bottom && l < b.right + 6 && b.left < r) {
            l = maxOf(l, b.right + 6)
        }
        if (r < l + 40) r = minOf(screenW, l + 40)
        return l to r
    }

    private fun markerLayoutParams(frozenY: Int, heightPx: Int, left: Int, widthPx: Int): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            widthPx.coerceAtLeast(40), heightPx,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START; x = left; y = frozenY - heightPx / 2
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
    }

    private fun showFrozenMarker(left: Int, y: Int, right: Int, durationMs: Long, captureBand: RectPx? = null) {
        if (isBotMarkerFrozen()) return
        val density = context.resources.displayMetrics.density
        // Altura PAR: centro da janelinha = Y exato da compra, sem
        // deslocamento de meio pixel/divisão inteira.
        val heightPx = ((16f * density).toInt().coerceAtLeast(12) / 2) * 2
        val (screenW, _) = screenSize()
        val (segLeft, segRight) = clipMarkerSegment(left, right, y, screenW)
        // View nova a cada entrada: nenhum estado da anterior reaproveitado.
        val marker = BotMarkerView(context)
        botMarkerView = marker
        val generation = ++botMarkerGeneration
        botMarkerFrozenLeft = segLeft; botMarkerFrozenY = y; botMarkerFrozenRight = segRight
        botMarkerFrozenUntilElapsed = SystemClock.elapsedRealtime() + durationMs
        // Linha no centro da janelinha fina; a posição na tela é o y
        // da janela, congelado na compra e nunca atualizado.
        marker.setLine(0f, heightPx / 2f, (segRight - segLeft).toFloat(), 3f * density)
        try {
            val mp = markerLayoutParams(y, heightPx, segLeft, segRight - segLeft)
            botMarkerParams = mp; botMarkerHeightPx = heightPx
            wm.addView(marker, mp)
            val half = (3f * density).toInt().coerceAtLeast(2)
            botMarkerBounds = captureBand ?: RectPx(segLeft, y - half, segRight, y + half)
            botMarkerExpiry?.let { markerHandler.removeCallbacks(it) }
            val expiry = Runnable {
                if (generation == botMarkerGeneration &&
                    SystemClock.elapsedRealtime() >= botMarkerFrozenUntilElapsed) {
                    clearBotMarker(force = true)
                }
            }
            botMarkerExpiry = expiry
            markerHandler.postDelayed(expiry, durationMs)
            startMarkerTick(generation)
            renderProgressCountdown()
        } catch (t: Throwable) {
            if (generation == botMarkerGeneration) clearBotMarker(force = true)
        }
    }

    /**
     * Tique próprio de 200ms, desacoplado dos quadros: o contador anda
     * pelo tempo real mesmo se a tela ficar estática/sem quadro novo
     * (antes só atualizava quando um quadro era processado e pulava
     * segundos, de 2 em 2). Não toca na janela da linha.
     */
    private fun startMarkerTick(generation: Int) {
        botMarkerTick?.let { markerHandler.removeCallbacks(it) }
        val tick = object : Runnable {
            override fun run() {
                if (generation != botMarkerGeneration) return
                if (!isBotMarkerFrozen()) return
                // Só o contador. A janela da linha NÃO é tocada aqui:
                // nada de pin, reanexar ou updateViewLayout.
                renderProgressCountdown()
                markerHandler.postDelayed(this, 200L)
            }
        }
        botMarkerTick = tick
        markerHandler.postDelayed(tick, 200L)
    }

    private val secondsPattern = Regex("""\b\d{1,2}\s*(s|seg|segundos)\b""")

    /** Segundos restantes pelo relógio real: 30 na compra, 29, 28... */
    private fun remainingSeconds(): Int {
        val ms = botMarkerFrozenUntilElapsed - SystemClock.elapsedRealtime()
        return ((ms + 999L) / 1000L).toInt().coerceIn(0, 30)
    }

    private fun withCorrectedSeconds(message: String): String {
        if (!isBotMarkerFrozen()) return message
        return secondsPattern.replaceFirst(message, "${remainingSeconds()}s")
    }

    private fun renderProgressCountdown() {
        val template = progressTemplate ?: return
        if (!isBotMarkerFrozen()) return
        if (System.currentTimeMillis() < cycleMessageUntil) return
        val text = withCorrectedSeconds(template)
        if (nextMoveText.text.toString() != text) {
            nextMoveText.text = text
            nextMoveText.setTextColor(botDirectionColor(template))
        }
    }

    // 1.29: NÃO existe função de mover a linha. A janela nasce no
    // pixel absoluto da compra (showFrozenMarker) e nenhum caminho
    // chama updateViewLayout nela durante os 30s. O antigo
    // moveBotMarkerToCaptureY (âncoras/gate) foi removido: era por
    // ele que a linha subia junto com o gráfico.

    /** Compatibilidade antiga: reposicionar direto continua proibido. */
    fun updateBotMarkerAtY(
        yCapture: Float,
        chartRegion: RectPx?,
        captureWidth: Int,
        captureHeight: Int
    ) { /* linha congelada no pixel da compra: nunca move */ }

    /** Reposicionar a linha congelada é proibido: no-op permanente. */
    fun updateBotMarker(
        anchorPrice: Double,
        chartRegion: RectPx?,
        captureWidth: Int,
        captureHeight: Int
    ) { /* linha fixa no Y da compra até expirar */ }

    private class BotMarkerView(context: Context) : View(context) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB65CFF.toInt()
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            setShadowLayer(5f, 0f, 0f, 0xFF7B2CBF.toInt())
        }
        private var x1 = 0f
        private var x2 = 0f
        private var lineY = 0f
        fun setLine(left: Float, y: Float, right: Float, width: Float) {
            x1 = left; x2 = right; lineY = y; paint.strokeWidth = width
        }
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            canvas.drawLine(x1, lineY, x2, lineY, paint)
        }
    }

    fun clearBotMarker(force: Boolean = false) {
        // Durante os 30s, clear comum (novo ciclo, recalibragem, quadro
        // sem linha de preço) NÃO apaga a linha congelada.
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
        botMarkerBounds = null
        botMarkerParams = null
    }

    /** A calibragem é automática; só informa a etapa, sem botão na janela. */
    fun showCalibrating(auto: Boolean) {
        setAnalysisProgress(if (auto)
            "MUDANÇA DETECTADA\nRecalibrando o gráfico automaticamente."
        else "CALIBRANDO O GRÁFICO\nAjustando a leitura automaticamente.")
    }

    fun showCalibrationDone(candleCount: Int, regionText: String, auto: Boolean) {
        setAnalysisProgress("GRÁFICO RECALIBRADO\nAnálise reiniciada automaticamente.")
    }

    fun setStatus(text: String) {
        val compact = when {
            text.contains("encerrada pelo sistema", ignoreCase = true) ->
                "CAPTURA PAUSADA\nInicie a captura novamente no aplicativo."
            text.contains("falha", ignoreCase = true) || text.contains("erro", ignoreCase = true) ->
                "PROBLEMA NA CAPTURA\nVerifique a captura e tente novamente."
            text.contains("cobrindo o gráfico", ignoreCase = true) ->
                "ANÁLISE PARCIAL\nMantendo a última leitura válida."
            else -> "ANALISANDO O GRÁFICO\nProcurando uma nova oportunidade."
        }
        setAnalysisProgress(compact)
    }

    /** Atualiza a contagem persistente de previsões internas validadas. */
    fun setBotAccuracy(hits: Int, misses: Int) {
        accuracyText.text = "BOT  •  Acertos: $hits   Erros: $misses"
    }

    private fun botDirectionColor(message: String): Int {
        val value = message.uppercase()
        return when {
            value.contains("COMPRA") || value.contains("SUBIDA") ||
                value.contains("SUBIR") || value.contains("ALTA /") ->
                0xFF4CAF50.toInt()
            value.contains("VENDA") || value.contains("DESCIDA") ||
                value.contains("DESCER") || value.contains("BAIXA /") ||
                value.contains("NÃO CONFIRMADA") || value.contains("CONTRA A HIPÓTESE") ||
                value.contains("FALHOU") ->
                0xFFF44336.toInt()
            else -> 0xFFFFD54F.toInt()
        }
    }

    fun setAnalysisProgress(message: String) {
        if (System.currentTimeMillis() < cycleMessageUntil) return
        // 1.26: contando os 30s da marcação, o painel FICA na tela da
        // marcação com o contador. Mensagem sem contador (ex.: voltar
        // pro NEUTRO no meio) não sobrescreve — era o pisca-pisca.
        if (isBotMarkerFrozen() && progressTemplate != null &&
            !secondsPattern.containsMatchIn(message)) return
        // Guarda o molde da mensagem do contador: o tique de 200ms
        // reexibe com o segundo certo pelo relógio real, e mensagem
        // atrasada de quadro velho nunca mostra número pulado/velho.
        if (isBotMarkerFrozen() && secondsPattern.containsMatchIn(message)) {
            progressTemplate = message
        }
        nextMoveText.text = withCorrectedSeconds(message)
        nextMoveText.setTextColor(botDirectionColor(message))
    }

    fun showCycleResult(message: String, durationMs: Long = 1_400L) {
        if (isBotMarkerFrozen() && progressTemplate != null) return
        cycleMessageUntil = System.currentTimeMillis() + durationMs
        nextMoveText.text = message
        nextMoveText.setTextColor(botDirectionColor(message))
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
        detail: String = "",
        currentDirection: com.iutraderai.analysis.CandleDirection? = null,
        detailDisplay: String = ""
    ) {
        // A tendência geral é calculada pelos candles fechados e mantém
        // sua própria força. O candle em formação é mostrado separadamente,
        // para não rotular uma subida atual como "baixa fraca" (ou vice-versa).
        val (trendLabel, trendColor) = when (trend) {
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
        trendText.text = "Tendência geral: $trendLabel$strengthLabel" +
            if (provisional && candleCount >= 3) " (provisória)" else ""
        trendText.setTextColor(trendColor)

        val (movementLabel, movementColor) = when (currentDirection) {
            com.iutraderai.analysis.CandleDirection.ALTA -> "SUBINDO" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.CandleDirection.BAIXA -> "DESCENDO" to 0xFFF44336.toInt()
            com.iutraderai.analysis.CandleDirection.NEUTRO -> "SEM MOVIMENTO" to 0xFFFFD54F.toInt()
            null -> "AGUARDANDO MOVIMENTO" to 0xFFFFD54F.toInt()
        }
        readingText.text = "Movimento atual: $movementLabel"
        readingText.setTextColor(movementColor)
        // 1.36: indicadores só de exibição, com valores reais já
        // calculados (força, votos de confluência, qualidade da
        // leitura e nº de candles). Nada inventado, nada vai pro bot.
        fun bar(filled: Int, total: Int = 10): String {
            val f = filled.coerceIn(0, total)
            return "█".repeat(f) + "░".repeat(total - f)
        }
        val strengthFilled = when (strength) {
            com.iutraderai.analysis.TrendStrength.FORTE -> 10
            com.iutraderai.analysis.TrendStrength.MODERADA -> 6
            com.iutraderai.analysis.TrendStrength.FRACA -> 3
            com.iutraderai.analysis.TrendStrength.INDEFINIDA -> 0
        }
        val strengthName = when (strength) {
            com.iutraderai.analysis.TrendStrength.FORTE -> "muito forte"
            com.iutraderai.analysis.TrendStrength.MODERADA -> "moderada"
            com.iutraderai.analysis.TrendStrength.FRACA -> "fraca"
            com.iutraderai.analysis.TrendStrength.INDEFINIDA -> "indefinida"
        }
        val confLine = votes?.let {
            "Confluência ↑${it.alta} ↓${it.baixa} ↔${it.lateral}"
        } ?: "Confluência —"
        val qualityLine = if (confidence >= 0.0) {
            val pct = (confidence.coerceIn(0.0, 1.0) * 100).toInt()
            "Qualidade ${bar(pct / 10)} $pct%"
        } else "Qualidade —"
        indicatorsText.text = "Força ${bar(strengthFilled)} $strengthName\n" +
            "$confLine • $candleCount candles\n$qualityLine"
        // Linha de detalhe só pra exibição; não alimenta o bot.
        if (detailDisplay.isNotEmpty() && detailText.text.toString() != detailDisplay) {
            detailText.text = detailDisplay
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
        cycleMessageUntil = 0L
        nextMoveText.text = label
        nextMoveText.setTextColor(color)
        root.postDelayed({ if (signalToken == token) clearNextMove() }, 3_000L)
    }

    /** Limpa o sinal expirado sem alterar a leitura descritiva do gráfico. */
    fun clearNextMove() {
        // Contando a marcação: não troca o painel no meio da contagem.
        if (isBotMarkerFrozen() && progressTemplate != null) return
        signalToken++
        cycleMessageUntil = 0L
        nextMoveText.text = "ANALISANDO O GRÁFICO\nGerando uma nova previsão interna."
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
