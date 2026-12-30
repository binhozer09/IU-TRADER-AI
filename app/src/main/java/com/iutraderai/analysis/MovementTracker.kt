package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Leitura do movimento atual em tempo real, separada da tendência geral.
 * Também identifica impulsos bruscos de preço para o detector de reversão.
 */
class MovementTracker {
    var direction: CandleDirection? = null
        private set
    var isBrusque: Boolean = false
        private set
    private var referenceY: Int? = null
    private var lastEventAt = 0L
    private var brusqueUntil = 0L

    fun onPriceY(y: Int, now: Long): CandleDirection? {
        val reference = referenceY
        if (reference == null) {
            referenceY = y
            return current(now)
        }
        val deltaY = y - reference
        when {
            // Mudança maior costuma ser rolagem/reescalonamento da tela.
            abs(deltaY) > 120 -> referenceY = y
            abs(deltaY) >= 2 -> {
                direction = if (deltaY < 0) CandleDirection.ALTA else CandleDirection.BAIXA
                referenceY = y
                lastEventAt = now
                // Exige deslocamento forte: 24px ou mais em um intervalo de captura
                // (~450ms). Oscilações pequenas não são impulso brusco.
                if (abs(deltaY) >= 24) {
                    isBrusque = true
                    brusqueUntil = now + 1_800L
                }
            }
        }
        return current(now)
    }

    /** Alternativa quando a linha de preço não foi encontrada no quadro. */
    fun onCandleStep(step: Double, now: Long): CandleDirection? {
        when {
            step >= 0.004 -> {
                direction = CandleDirection.ALTA
                lastEventAt = now
                if (step >= 0.025) {
                    isBrusque = true
                    brusqueUntil = now + 1_800L
                }
            }
            step <= -0.004 -> {
                direction = CandleDirection.BAIXA
                lastEventAt = now
                if (step <= -0.025) {
                    isBrusque = true
                    brusqueUntil = now + 1_800L
                }
            }
        }
        return current(now)
    }

    fun current(now: Long): CandleDirection? {
        if (brusqueUntil > 0L && now >= brusqueUntil) {
            isBrusque = false
            brusqueUntil = 0L
        }
        if (lastEventAt > 0L && now - lastEventAt >= 1_800L) {
            direction = CandleDirection.NEUTRO
            lastEventAt = 0L
            referenceY = null
            isBrusque = false
            brusqueUntil = 0L
        }
        return direction
    }
}
