package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Leitura do movimento atual e detecção de impulso brusco ao vivo.
 * Na janela de 270ms: deslocamento para baixo (vermelho) >=65px;
 * deslocamento para cima (verde) >=68px. Heurística visual do app.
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

    // Padrão visual enviado pelo usuário: queda de 51px em até 6.300ms.
    // Y cresce para baixo. Mantém amostras recentes da linha de preço ao vivo,
    // sem consultar candles históricos ou candles vizinhos.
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
            return true
        }
        return false
    }

    // Exibição "Movimento atual": SOMENTE o preço agora, quadro a quadro.
    // Separada de direction/brusque (que alimentam a decisão e não mudam):
    // a janela de 270ms acima segurava a direção já feita e renovava o
    // tempo a cada quadro, então a tela mostrava SUBINDO com o preço já
    // descendo. Aqui a âncora só anda quando o preço anda 2px de verdade;
    // inversão de 2px troca na hora e quadro parado não renova o tempo.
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

    /** Fallback de exibição sem linha de preço: passo do fechamento do
     *  candle em formação entre quadros (não o passo contra o candle
     *  anterior, que é fixo e segurava direção velha). */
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

    fun onPriceY(y: Int, now: Long): CandleDirection? {
        displayOnPriceY(y, now)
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

        // Coordenada Y cresce para baixo: vermelho/queda = BAIXA (65px);
        // coordenada Y diminui para cima: verde/subida = ALTA (68px).
        if (elapsed in 0L..270L && !isBrusque) {
            when {
                windowDelta >= 65 -> {
                    brusqueDirection = CandleDirection.BAIXA
                    isBrusque = true
                    brusqueUntil = now + 1_800L
                }
                windowDelta <= -68 -> {
                    brusqueDirection = CandleDirection.ALTA
                    isBrusque = true
                    brusqueUntil = now + 1_800L
                }
            }
        }

        previousY = y
        if (elapsed > 270L) {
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
