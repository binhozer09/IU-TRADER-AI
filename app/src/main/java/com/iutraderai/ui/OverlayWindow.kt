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
    private val readingText = TextView(context)
    private val confirmText = TextView(context)
    private val signalText = TextView(context)
    private val nextMoveText = TextView(context)
    private val statusText = TextView(context)
    private val bodyViews = mutableListOf<android.view.View>()
    private val expandOnlyViews = mutableListOf<android.view.View>()
    private lateinit var btnMin: Button
    private lateinit var titleText: TextView
    private var minimized = false
    @Volatile private var added = false
    @Volatile private var cachedBounds = RectPx(0, 0, 1, 1)
    private var lastBitmap: Bitmap? = null
    private var lastMovementShown: String = ""
    private var signalToken = 0
    @Volatile private var cycleMessageUntil = 0L
    private val markerHandler = Handler(Looper.getMainLooper())
    private var botMarkerView: BotMarkerView? = null
    @Volatile private var botMarkerBounds: RectPx? = null
    private var botMarkerExpiry: Runnable? = null
    @Volatile private var botMarkerFrozenUntilElapsed = 0L
    private var botMarkerGeneration = 0
    private var botMarkerFrozenLeft = 0
    private var botMarkerFrozenY = 0
    private var botMarkerFrozenRight = 0
    private var botMarkerHeightPx = 0
    private var botMarkerTick: Runnable? = null
    private var botMarkerParams: WindowManager.LayoutParams? = null
    private var progressTemplate: String? = null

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
        signalText.apply { text = "SINAL: AGUARDANDO CONFIRMAÇÃO"; textSize = 17f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD); setPadding(0, dp(8), 0, dp(8)) }
        nextMoveText.apply {
            text = "PRÓXIMO MOVIMENTO: AGUARDAR\nQualidade: aguardando candles"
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


        val rowTrend = row("\u2197", trendText)
        val rowReading = row("\u25CE", readingText)
        val rowConfirm = row("\u2713", confirmText)
        // Interface simplificada: manter somente o indicador de movimento
        // atual (SUBINDO/DESCENDO ou SUBIDA/DESCIDA BRUSCA).
        // Os textos antigos de leitura, entrada, previsão, qualidade,
        // diagnóstico visual e calibração não fazem parte desta tela.
        bodyViews.add(rowTrend)
        nextMoveText.apply { text = "BOT: AGUARDANDO UMA ENTRADA"; textSize = 15f; setTextColor(0xFFFFD54F.toInt()); setTypeface(android.graphics.Typeface.DEFAULT_BOLD); setPadding(0, dp(10), 0, dp(10)); setBackgroundColor(0x332A3648) }
        bodyViews.add(nextMoveText)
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
        nextMoveText.apply {
            text = "ANALISANDO O GRÁFICO\nValidação silenciosa em andamento. O sinal aparece após nova confirmação."
            textSize = 15f
            setTextColor(0xFFFFD54F.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(10), 0, dp(10))
            setBackgroundColor(0x332A3648)
        }

        // Mantém Tendência e Leitura em tempo real; remove confirmação,
        // detalhes técnicos e botão de calibragem.
        bodyViews.add(row("↗", trendText))
        bodyViews.add(row("◎", readingText))
        bodyViews.add(nextMoveText)
        accuracyText.apply {
            text = "BOT  •  Acertos: 0   Erros: 0"
            textSize = 14f
            setTextColor(0xFFE0F2F1.toInt())
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setPadding(0, dp(8), 0, dp(2))
        }
        bodyViews.add(accuracyText)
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

    fun startBotEntry(signal: com.iutraderai.analysis.TradeSignal, yCapture: Int, chartRegion: RectPx?, durationMs: Long, captureWidth: Int, captureHeight: Int) {
        if (signal == com.iutraderai.analysis.TradeSignal.AGUARDAR || isBotMarkerFrozen()) return
        val label = if (signal == com.iutraderai.analysis.TradeSignal.COMPRA) "BOT: COMPRA / SUBIR" else "BOT: VENDA / DESCER"
        progressTemplate = "$label • 30s"
        cycleMessageUntil = 0L
        showBotMarkerAtY(yCapture, chartRegion, durationMs, captureWidth, captureHeight)
        renderProgressCountdown()
    }

    fun showWaitingForEntry() {
        if (isBotMarkerFrozen()) return
        progressTemplate = null
        nextMoveText.text = "BOT: AGUARDANDO UMA ENTRADA"
        nextMoveText.setTextColor(0xFFFFD54F.toInt())
    }
    fun setStatus(text: String) { statusText.text = text }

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
        readingText.text = ""
        confirmText.text = "Leitura em tempo real · $candleCount candles"
        when (signal) {
            com.iutraderai.analysis.TradeSignal.COMPRA -> {
                signalText.text = "ENTRADA: COMPRA / SUBIR — QUEDA BRUSCA"
                signalText.setTextColor(0xFF4CAF50.toInt())
            }
            com.iutraderai.analysis.TradeSignal.VENDA -> {
                signalText.text = "ENTRADA: VENDA / DESCER — ALTA BRUSCA"
                signalText.setTextColor(0xFFF44336.toInt())
            }
            else -> {
                signalText.text = "ENTRADA: AGUARDANDO — $signalReason"
                signalText.setTextColor(0xFFFFD54F.toInt())
            }
        }
        statusText.text = "Detector visual: $coloredColumns colunas; " +
            "$rejected segmentos rejeitados em área ${areaW}x${areaH}."
    }

    /** Previsão independente do próximo movimento, sem executar ordens. */
    fun setNextMove(prediction: com.iutraderai.analysis.NextMovePrediction) {
        if (isBotMarkerFrozen()) return
        val (label, color) = when (prediction.direction) {
            com.iutraderai.analysis.NextMove.SUBIR -> "SUBIR" to 0xFF4CAF50.toInt()
            com.iutraderai.analysis.NextMove.DESCER -> "DESCER" to 0xFFF44336.toInt()
            com.iutraderai.analysis.NextMove.AGUARDAR -> "AGUARDAR" to 0xFFFFD54F.toInt()
        }
        val reasons = prediction.reasons.joinToString(" • ")
        nextMoveText.text = "PRÓXIMO MOVIMENTO: $label\n" +
            "Qualidade dos sinais: ${prediction.quality}/100 (não é probabilidade)\n" +
            prediction.detail + if (reasons.isNotBlank()) "\n$reasons" else ""
        nextMoveText.setTextColor(color)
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
