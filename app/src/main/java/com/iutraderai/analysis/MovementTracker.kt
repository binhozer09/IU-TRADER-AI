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
    // deslocamento da linha de preço entre o quadro anterior e o atual.
    private var instantPrevY: Int? = null
    private var instantDirection: CandleDirection? = null
    private var instantLastEventAt = 0L

    fun instantDisplayOnPriceY(y: Int, now: Long): CandleDirection? {
        val prev = instantPrevY
        instantPrevY = y
        if (prev == null) return currentInstantDisplay(now)
        val delta = y - prev
        when {
            kotlin.math.abs(delta) > 120 -> {
                instantDirection = CandleDirection.NEUTRO; instantLastEventAt = 0L
            }
            delta < 0 -> { instantDirection = CandleDirection.ALTA; instantLastEventAt = now }
            delta > 0 -> { instantDirection = CandleDirection.BAIXA; instantLastEventAt = now }
        }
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
        instantPrevY = null; instantDirection = null; instantLastEventAt = 0L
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
