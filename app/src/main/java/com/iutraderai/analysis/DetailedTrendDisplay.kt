package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.pow

/**
 * Leitura de tendência detalhada SÓ PARA EXIBIÇÃO na janelinha (1.25).
 * NÃO alimenta o bot: ele continua recebendo só a tendência geral e o
 * movimento atuais de sempre, sem mudar cálculo nem caminho. Isto aqui
 * é texto pra ele ver: fechados x em formação, peso maior pros
 * recentes, topos/fundos e força fraca/moderada/forte.
 */
object DetailedTrendDisplay {

    fun describe(candles: List<Candle>): String {
        if (candles.size < 4) return "Detalhe: aguardando candles"
        val ordered = candles.sortedBy { it.centerX }
        val forming = ordered.last()
        val closed = ordered.dropLast(1).takeLast(20)

        // Fechados com peso maior pros recentes (decaimento 0.85/candle)
        // e corpo maior pesando mais que corpo pequeno.
        var weighted = 0.0
        var weightSum = 0.0
        closed.forEachIndexed { i, c ->
            val recency = 0.85.pow((closed.size - 1 - i).toDouble())
            val body = abs(c.close - c.open).coerceAtLeast(0.0001)
            val sign = when (c.direction) {
                CandleDirection.ALTA -> 1.0
                CandleDirection.BAIXA -> -1.0
                CandleDirection.NEUTRO -> 0.0
            }
            weighted += sign * recency * body
            weightSum += recency * body
        }
        val score = if (weightSum > 0) (weighted / weightSum).coerceIn(-1.0, 1.0) else 0.0
        val closedLabel = when {
            score > 0.15 -> "fechados em alta"
            score < -0.15 -> "fechados em baixa"
            else -> "fechados laterais"
        }
        val strength = when {
            abs(score) >= 0.55 -> "força forte"
            abs(score) >= 0.30 -> "força moderada"
            abs(score) > 0.15 -> "força fraca"
            else -> "sem força"
        }
        val formingLabel = when (forming.direction) {
            CandleDirection.ALTA -> "formando subindo"
            CandleDirection.BAIXA -> "formando descendo"
            CandleDirection.NEUTRO -> "formando parado"
        }
        return "Detalhe: $closedLabel • $formingLabel\n" +
            "${structureLabel(closed)} • $strength"
    }

    /** Topos e fundos recentes subindo, descendo ou misturados. */
    private fun structureLabel(closed: List<Candle>): String {
        if (closed.size < 6) return "topos/fundos em formação"
        val half = closed.size / 2
        val first = closed.take(half)
        val second = closed.drop(half)
        val topsUp = second.maxOf { it.high } > first.maxOf { it.high } + 0.005
        val topsDown = second.maxOf { it.high } < first.maxOf { it.high } - 0.005
        val bottomsUp = second.minOf { it.low } > first.minOf { it.low } + 0.005
        val bottomsDown = second.minOf { it.low } < first.minOf { it.low } - 0.005
        return when {
            topsUp && bottomsUp -> "topos e fundos subindo"
            topsDown && bottomsDown -> "topos e fundos descendo"
            topsUp || bottomsUp -> "topos/fundos tentando subir"
            topsDown || bottomsDown -> "topos/fundos tentando descer"
            else -> "topos e fundos laterais"
        }
    }
}
