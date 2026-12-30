package com.iutraderai.analysis

import kotlin.math.abs

/**
 * 1.63: movimento atual = preço AGORA, leitura separada da tendência
 * geral. Não recebe tendência/score/janela de candles: só o tick da
 * linha de preço (Y absoluto da tela; Y menor = preço maior = ALTA,
 * Y maior = preço menor = BAIXA). Antes o movimento vinha de
 * MovementDirection.fromCandles (janela de 6 candles, leitura tipo
 * tendência) com prioridade sobre o tick e renovando o timeout a
 * cada quadro: foto 30/12 18:09, preço subindo e "DESCENDO" travado.
 * O timestamp só renova em evento real de direção, então parado
 * vira NEUTRO no timeout e inversão de 2px troca na hora.
 */
class MovementTracker {
    var direction: CandleDirection? = null
        private set
    private var referenceY: Int? = null
    private var lastEventAt = 0L

    fun onPriceY(y: Int, now: Long): CandleDirection? {
        val reference = referenceY
        if (reference == null) {
            referenceY = y
            return current(now)
        }
        val deltaY = y - reference
        when {
            // Salto grande = reescala/rolagem do gráfico, não é tick:
            // só recentra, sem inventar direção nem renovar timeout.
            abs(deltaY) > 40 -> referenceY = y
            abs(deltaY) >= 2 -> {
                direction = if (deltaY < 0) CandleDirection.ALTA
                    else CandleDirection.BAIXA
                referenceY = y
                lastEventAt = now
            }
        }
        return current(now)
    }

    /** Sem linha de preço no quadro: passo do candle em formação. */
    fun onCandleStep(step: Double, now: Long): CandleDirection? {
        when {
            step >= 0.004 -> {
                direction = CandleDirection.ALTA; lastEventAt = now
            }
            step <= -0.004 -> {
                direction = CandleDirection.BAIXA; lastEventAt = now
            }
        }
        return current(now)
    }

    fun current(now: Long): CandleDirection? {
        if (lastEventAt > 0L && now - lastEventAt >= 1_800L) {
            direction = CandleDirection.NEUTRO
            lastEventAt = 0L
            referenceY = null
        }
        return direction
    }
}
