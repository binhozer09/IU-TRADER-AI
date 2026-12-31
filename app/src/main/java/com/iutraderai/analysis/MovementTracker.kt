package com.iutraderai.analysis

/** Leitura visual do movimento atual da linha de preço. */
class MovementTracker {
    var direction: CandleDirection? = null; private set
    var isBrusque: Boolean = false; private set
    var brusqueDirection: CandleDirection? = null; private set
    var displayDirection: CandleDirection? = null; private set
    private var displayAnchorY: Int? = null
    private var displayAnchorClose: Double? = null
    private var displayLastEventAt = 0L
    private var pendingDisplayDirection: CandleDirection? = null
    private var pendingDisplayCount = 0
    // Exibição instantânea (só tela, nunca alimenta o bot): direção do
    // quadro anterior para o atual, sem janela, sem limiar de 2 px e sem
    // confirmação. Mexeu 1 px pra baixo = DESCENDO na hora; pra cima =
    // SUBINDO. SEM MOVIMENTO só quando o preço fica realmente parado.
    private var instantDirection: CandleDirection? = null
    private var instantLastEventAt = 0L
    private var instantPrevY: Int? = null
    private var instantPrevClose: Double? = null

    fun instantDisplayOnPriceY(y: Int, now: Long): CandleDirection? =
        instantDisplay(y, null, now)

    /**
     * Movimento exibido quadro a quadro. O fechamento do candle em
     * formação entra junto porque ele mexe mesmo quando a linha de preço
     * fica no mesmo pixel (descida lenta) ou não é detectada no quadro.
     */
    fun instantDisplay(y: Int?, close: Double?, now: Long): CandleDirection? {
        var moved: CandleDirection? = null
        if (close != null && close.isFinite()) {
            val prev = instantPrevClose
            if (prev != null) {
                val delta = close - prev
                if (kotlin.math.abs(delta) > 0.20) {
                    // Troca de cena/zoom: não é movimento do preço.
                    instantDirection = CandleDirection.NEUTRO; instantLastEventAt = 0L
                } else if (delta != 0.0) {
                    moved = if (delta > 0) CandleDirection.ALTA else CandleDirection.BAIXA
                }
            }
            instantPrevClose = close
        }
        if (y != null) {
            val prev = instantPrevY
            if (prev != null) {
                val delta = y - prev
                if (kotlin.math.abs(delta) > 120) {
                    instantDirection = CandleDirection.NEUTRO; instantLastEventAt = 0L
                    moved = null
                } else if (moved == null && delta != 0) {
                    moved = if (delta < 0) CandleDirection.ALTA else CandleDirection.BAIXA
                }
            }
            instantPrevY = y
        }
        if (moved != null) { instantDirection = moved; instantLastEventAt = now }
        return currentInstantDisplay(now)
    }

    fun currentInstantDisplay(now: Long): CandleDirection? {
        if (instantLastEventAt > 0L && now - instantLastEventAt >= 700L) {
            instantDirection = CandleDirection.NEUTRO; instantLastEventAt = 0L
        }
        return instantDirection
    }

    /** Caminho do bot: lógica anterior intacta (confirmação e retenção). */
    fun botOnPriceY(y: Int, now: Long): CandleDirection? = displayOnPriceY(y, now)
    fun currentBot(now: Long): CandleDirection? = currentDisplay(now)

    fun displayOnPriceY(y: Int, now: Long): CandleDirection? {
        val anchor = displayAnchorY
        if (anchor == null) { displayAnchorY = y; return currentDisplay(now) }
        val delta = y - anchor
        if (kotlin.math.abs(delta) > 120) {
            displayAnchorY = y; displayDirection = CandleDirection.NEUTRO; displayLastEventAt = 0L
            pendingDisplayDirection = null; pendingDisplayCount = 0
            return currentDisplay(now)
        }
        if (kotlin.math.abs(delta) >= 2) {
            val candidate = if (delta < 0) CandleDirection.ALTA else CandleDirection.BAIXA
            if (pendingDisplayDirection == candidate) pendingDisplayCount++ else { pendingDisplayDirection = candidate; pendingDisplayCount = 1 }
            if (pendingDisplayCount >= 2) {
                displayDirection = candidate; displayAnchorY = y; displayLastEventAt = now
                pendingDisplayDirection = null; pendingDisplayCount = 0
            }
        } else { pendingDisplayDirection = null; pendingDisplayCount = 0 }
        return currentDisplay(now)
    }

    @Synchronized fun reset() {
        direction = null; isBrusque = false; brusqueDirection = null; displayDirection = null
        displayAnchorY = null; displayAnchorClose = null; displayLastEventAt = 0L
        pendingDisplayDirection = null; pendingDisplayCount = 0
        instantDirection = null; instantLastEventAt = 0L
        instantPrevY = null; instantPrevClose = null
    }

    fun displayOnCandleClose(close: Double, now: Long): CandleDirection? {
        val anchor = displayAnchorClose
        if (anchor == null) { displayAnchorClose = close; return currentDisplay(now) }
        val delta = close - anchor
        if (kotlin.math.abs(delta) >= 0.003) {
            displayDirection = if (delta > 0) CandleDirection.ALTA else CandleDirection.BAIXA
            displayAnchorClose = close; displayLastEventAt = now
        }
        return currentDisplay(now)
    }

    fun currentDisplay(now: Long): CandleDirection? {
        // Mantém o último movimento por 2,5s para permitir a confirmação do previsor.
        if (displayLastEventAt > 0L && now - displayLastEventAt >= 2500L) {
            displayDirection = CandleDirection.NEUTRO; displayLastEventAt = 0L
            displayAnchorY = null; displayAnchorClose = null
            pendingDisplayDirection = null; pendingDisplayCount = 0
        }
        return displayDirection
    }
    fun onPriceY(y: Int, now: Long): CandleDirection? = displayOnPriceY(y, now)
    fun onCandleStep(step: Double, now: Long): CandleDirection? {
        direction = when { step >= 0.004 -> CandleDirection.ALTA; step <= -0.004 -> CandleDirection.BAIXA; else -> direction }
        return direction
    }
    fun current(now: Long): CandleDirection? = direction
}
