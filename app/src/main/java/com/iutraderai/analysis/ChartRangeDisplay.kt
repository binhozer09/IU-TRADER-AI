package com.iutraderai.analysis

import kotlin.math.roundToInt

/**
 * Analisador do quadro (máxima/mínima) SÓ PARA EXIBIÇÃO na janelinha.
 *
 * Lê os candles já detectados e descreve, para ele ver, onde o preço
 * atual está entre a máxima e a mínima do quadro visível. Os valores
 * são relativos à região do gráfico (0% = base, 100% = topo), nunca
 * cotação real. Não envia nada para a tendência geral nem para o bot
 * e não altera nenhum cálculo existente.
 */
object ChartRangeDisplay {

    fun describe(candles: List<Candle>): String {
        if (candles.size < 3) return "Quadro: aguardando"
        val ordered = candles.sortedBy { it.centerX }
        val maximum = ordered.maxOf { it.high }
        val minimum = ordered.minOf { it.low }
        val range = maximum - minimum
        if (!range.isFinite() || range <= 0.0001) return "Quadro: aguardando"

        val current = ordered.last().close
        val positionPct = (((current - minimum) / range) * 100.0)
            .roundToInt().coerceIn(0, 100)
        val maximumPct = (maximum * 100.0).roundToInt().coerceIn(0, 100)
        val minimumPct = (minimum * 100.0).roundToInt().coerceIn(0, 100)
        val amplitudePct = (range * 100.0).roundToInt().coerceIn(0, 100)
        val positionLabel = when {
            positionPct >= 85 -> "perto máx"
            positionPct <= 15 -> "perto mín"
            positionPct >= 60 -> "parte alta"
            positionPct <= 40 -> "parte baixa"
            else -> "meio"
        }

        return "Quadro: máx $maximumPct% mín $minimumPct% • " +
            "preço $positionPct% $positionLabel • ampl $amplitudePct%"
    }
}
