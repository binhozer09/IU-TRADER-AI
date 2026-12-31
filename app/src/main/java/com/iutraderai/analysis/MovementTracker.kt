package com.iutraderai.analysis

/**
 * Leitura do movimento atual e detector exclusivo do padrão GIF.
 * A entrada é válida somente após deslocamento de 51px em até 6.300ms
 * na linha de preço ao vivo. Não existe detector alternativo de 270ms,
 * nem gatilho de entrada baseado em passos de candles.
 */
class MovementTracker {
    var direction: CandleDirection? = null
        private set
    var isBrusque: Boolean = false
        private set
    var brusqueDirection: CandleDirection? = null
        private set

    private val gifDropSamples = java.util.ArrayDeque<Pair<Long, Int>>()
    private var gifDropTriggered = false
    private var gifDropOriginY = 0
    private val gifRiseSamples = java.util.ArrayDeque<Pair<Long, Int>>()
    private var gifRiseTriggered = false
    private var gifRiseOriginY = 0

    /** Vermelho: preço cai (Y aumenta) 51px em até 6.300ms. */
    fun onGifDropPatternPriceY(y: Int, now: Long): Boolean {
        if (gifDropTriggered) {
            if (y <= gifDropOriginY + 5) {
                gifDropTriggered = false
                gifDropSamples.clear()
                gifDropSamples.addLast(now to y)
                return false
            }
            return true
        }
        gifDropSamples.addLast(now to y)
        while (gifDropSamples.isNotEmpty() &&
            now - gifDropSamples.peekFirst().first > 6_300L) {
            gifDropSamples.removeFirst()
        }
        if (gifDropSamples.isEmpty()) return false
        val originY = gifDropSamples.minOf { it.second }
        if (y - originY >= 51) {
            gifDropTriggered = true
            gifDropOriginY = originY
            isBrusque = true
            brusqueDirection = CandleDirection.BAIXA
            return true
        }
        return false
    }

    /** Verde: preço sobe (Y diminui) 51px em até 6.300ms. */
    fun onGifRisePatternPriceY(y: Int, now: Long): Boolean {
        if (gifRiseTriggered) {
            if (y >= gifRiseOriginY - 5) {
                gifRiseTriggered = false
                gifRiseSamples.clear()
                gifRiseSamples.addLast(now to y)
                return false
            }
            return true
        }
        gifRiseSamples.addLast(now to y)
        while (gifRiseSamples.isNotEmpty() &&
            now - gifRiseSamples.peekFirst().first > 6_300L) {
            gifRiseSamples.removeFirst()
        }
        if (gifRiseSamples.isEmpty()) return false
        val originY = gifRiseSamples.maxOf { it.second }
        if (originY - y >= 51) {
            gifRiseTriggered = true
            gifRiseOriginY = originY
            isBrusque = true
            brusqueDirection = CandleDirection.ALTA
            return true
        }
        return false
    }

    var displayDirection: CandleDirection? = null
        private set
    private var displayAnchorY: Int? = null
    private var displayAnchorClose: Double? = null
    private var displayLastEventAt = 0L

    fun displayOnPriceY(y: Int, now: Long): CandleDirection? {
        val anchor = displayAnchorY
        if (anchor == null) { displayAnchorY = y; return currentDisplay(now) }
        val delta = y - anchor
        if (kotlin.math.abs(delta) > 120) { displayAnchorY = y; return currentDisplay(now) }
        if (kotlin.math.abs(delta) >= 2) {
            displayDirection = if (delta < 0) CandleDirection.ALTA else CandleDirection.BAIXA
            displayAnchorY = y
            displayLastEventAt = now
        }
        return currentDisplay(now)
    }

    /** Fallback exclusivamente visual; nunca gera sinal de entrada. */
    fun displayOnCandleClose(close: Double, now: Long): CandleDirection? {
        val anchor = displayAnchorClose
        if (anchor == null) { displayAnchorClose = close; return currentDisplay(now) }
        val delta = close - anchor
        if (kotlin.math.abs(delta) >= 0.003) {
            displayDirection = if (delta > 0) CandleDirection.ALTA else CandleDirection.BAIXA
            displayAnchorClose = close
            displayLastEventAt = now
        }
        return currentDisplay(now)
    }

    fun currentDisplay(now: Long): CandleDirection? {
        if (displayLastEventAt > 0L && now - displayLastEventAt >= 1_800L) {
            displayDirection = CandleDirection.NEUTRO
            displayLastEventAt = 0L
            displayAnchorY = null
            displayAnchorClose = null
        }
        return displayDirection
    }

    /** Compatibilidade de leitura: só atualiza a exibição, sem gatilho antigo. */
    fun onPriceY(y: Int, now: Long): CandleDirection? = displayOnPriceY(y, now)

    /** Compatibilidade de leitura: passos de candle não geram entrada. */
    fun onCandleStep(step: Double, now: Long): CandleDirection? {
        direction = when {
            step >= 0.004 -> CandleDirection.ALTA
            step <= -0.004 -> CandleDirection.BAIXA
            else -> direction
        }
        return direction
    }

    fun current(now: Long): CandleDirection? = direction
}
