package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Leitura do movimento atual e detecção de impulso brusco ao vivo.
 * A janela acumula deslocamento por até 450ms; assim, a leitura não perde
 * uma queda/subida rápida quando a captura processa muitos quadros por segundo.
 */
class MovementTracker {
    var direction: CandleDirection? = null
        private set
    var isBrusque: Boolean = false
        private set
    var brusqueDirection: CandleDirection? = null
        private set

    private var previousY: Int? = null
    private var windowStartY: Int? = null
    private var windowStartedAt = 0L
    private var lastEventAt = 0L
    private var brusqueUntil = 0L

    fun onPriceY(y: Int, now: Long): CandleDirection? {
        val previous = previousY
        val start = windowStartY
        if (previous == null || start == null) {
            previousY = y
            windowStartY = y
            windowStartedAt = now
            return current(now)
        }

        val step = y - previous
        if (abs(step) > 120) {
            // Salto grande costuma ser reescala/troca de cena, não preço.
            previousY = y
            windowStartY = y
            windowStartedAt = now
            return current(now)
        }

        if (abs(step) >= 2) {
            direction = if (step < 0) CandleDirection.ALTA else CandleDirection.BAIXA
            lastEventAt = now
        }

        val elapsed = now - windowStartedAt
        val windowDelta = y - start
        if (abs(windowDelta) >= 2) {
            direction = if (windowDelta < 0) CandleDirection.ALTA else CandleDirection.BAIXA
            lastEventAt = now
        }
        if (elapsed in 0L..450L && abs(windowDelta) >= 24 && !isBrusque) {
            brusqueDirection = if (windowDelta < 0) CandleDirection.ALTA else CandleDirection.BAIXA
            isBrusque = true
            brusqueUntil = now + 1_800L
        }

        previousY = y
        if (elapsed > 450L) {
            windowStartY = y
            windowStartedAt = now
        }
        return current(now)
    }

    /** Alternativa quando a linha de preço não foi encontrada no quadro. */
    fun onCandleStep(step: Double, now: Long): CandleDirection? {
        when {
            step >= 0.004 -> {
                direction = CandleDirection.ALTA
                lastEventAt = now
                if (step >= 0.025 && !isBrusque) {
                    isBrusque = true
                    brusqueDirection = CandleDirection.ALTA
                    brusqueUntil = now + 1_800L
                }
            }
            step <= -0.004 -> {
                direction = CandleDirection.BAIXA
                lastEventAt = now
                if (step <= -0.025 && !isBrusque) {
                    isBrusque = true
                    brusqueDirection = CandleDirection.BAIXA
                    brusqueUntil = now + 1_800L
                }
            }
        }
        return current(now)
    }

    fun current(now: Long): CandleDirection? {
        if (brusqueUntil > 0L && now >= brusqueUntil) {
            isBrusque = false
            brusqueDirection = null
            brusqueUntil = 0L
        }
        if (lastEventAt > 0L && now - lastEventAt >= 1_800L) {
            direction = CandleDirection.NEUTRO
            lastEventAt = 0L
            previousY = null
            windowStartY = null
            windowStartedAt = 0L
            isBrusque = false
            brusqueDirection = null
            brusqueUntil = 0L
        }
        return direction
    }
}
