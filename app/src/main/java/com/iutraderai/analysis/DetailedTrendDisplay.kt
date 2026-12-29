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
data class DetailedTrendSignals(
    /** Direção ponderada de candles fechados, candle em formação e estrutura. */
    val score: Double,
    val closedScore: Double,
    val formingScore: Double,
    val structureScore: Double,
    val description: String
)

/** A mesma leitura detalhada da tela, agora também disponível ao preditor. */
object DetailedTrendDisplay {

    fun analyze(candles: List<Candle>): DetailedTrendSignals {
        if (candles.size < 4) return DetailedTrendSignals(
            0.0, 0.0, 0.0, 0.0, "Detalhe: aguardando candles"
        )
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
        val formingScore = when (forming.direction) {
            CandleDirection.ALTA -> 1.0
            CandleDirection.BAIXA -> -1.0
            CandleDirection.NEUTRO -> 0.0
        }
        val structureScore = structureScore(closed)
        val combined = (score * 0.55 + formingScore * 0.15 +
            structureScore * 0.30).coerceIn(-1.0, 1.0)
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
        val description = "Detalhe: $closedLabel • $formingLabel\n" +
            "${structureLabel(closed)} • $strength"
        return DetailedTrendSignals(combined, score, formingScore, structureScore, description)
    }

    fun describe(candles: List<Candle>): String = analyze(candles).description

    /** Converte a leitura textual de topos/fundos na força estrutural direcional. */
    private fun structureScore(closed: List<Candle>): Double {
        if (closed.size < 6) return 0.0
        val half = closed.size / 2
        val first = closed.take(half)
        val second = closed.drop(half)
        val scale = closed.map { (it.high - it.low).coerceAtLeast(0.0001) }.average()
        val highShift = (second.maxOf { it.high } - first.maxOf { it.high }) / (scale * 5.0)
        val lowShift = (second.minOf { it.low } - first.minOf { it.low }) / (scale * 5.0)
        return ((highShift + lowShift) / 2.0).coerceIn(-1.0, 1.0)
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
