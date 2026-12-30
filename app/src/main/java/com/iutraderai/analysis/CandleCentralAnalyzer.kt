package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Consolida características que vêm dos mesmos candles em uma única leitura.
 * Os grupos internos evitam que corpo, pavio, momentum e estrutura sejam
 * contados como vários votos independentes pelo preditor.
 */
data class CandleCentralAssessment(
    val direction: NextMove,
    /** Intensidade direcional consolidada de -1 a +1; não é probabilidade. */
    val score: Double,
    /** Qualidade estrutural/concordância de 0 a 100; não é taxa de acerto. */
    val strength: Int,
    val confidence: Double,
    val conflict: Boolean,
    val momentum: Double,
    val anatomy: Double,
    val structure: Double,
    val acceleration: Double
)

object CandleCentralAnalyzer {
    fun analyze(candles: List<Candle>): CandleCentralAssessment {
        val valid = candles.filter {
            it.open.isFinite() && it.close.isFinite() && it.high.isFinite() &&
                it.low.isFinite() && it.high > it.low && it.close <= it.high &&
                it.close >= it.low && it.open <= it.high && it.open >= it.low
        }.takeLast(24)

        if (valid.size < 8) return result(0.0, 0.0, 0.0, 0.0, 0.0, false)

        val avgRange = valid.map { it.high - it.low }.average().coerceAtLeast(0.0001)
        val closes = valid.map { it.close }
        fun move(bars: Int): Double {
            val n = minOf(bars, closes.size - 1)
            return if (n <= 0) 0.0 else
                ((closes.last() - closes[closes.size - 1 - n]) /
                    (avgRange * n * 0.85)).coerceIn(-1.0, 1.0)
        }

        // Momentum é um único grupo, não três votos separados.
        val short = move(3)
        val medium = move(6)
        val long = move(12)
        val momentum = (short * 0.25 + medium * 0.45 + long * 0.30).coerceIn(-1.0, 1.0)

        // Anatomia reúne corpo, posição do fechamento e rejeição por pavio.
        val recent = valid.takeLast(6)
        var bodySum = 0.0
        var closePositionSum = 0.0
        var rejectionSum = 0.0
        var weightSum = 0.0
        recent.forEachIndexed { index, candle ->
            val range = (candle.high - candle.low).coerceAtLeast(0.0001)
            val body = ((candle.close - candle.open) / range).coerceIn(-1.0, 1.0)
            val closePosition = (((candle.close - candle.low) / range) * 2.0 - 1.0)
                .coerceIn(-1.0, 1.0)
            val upper = (candle.high - maxOf(candle.open, candle.close)) / range
            val lower = (minOf(candle.open, candle.close) - candle.low) / range
            val rejection = (lower - upper).coerceIn(-1.0, 1.0)
            val weight = 0.70 + 0.30 * (index + 1) / recent.size
            bodySum += body * weight
            closePositionSum += closePosition * weight
            rejectionSum += rejection * weight
            weightSum += weight
        }
        val anatomy = ((bodySum / weightSum) * 0.55 +
            (closePositionSum / weightSum) * 0.25 +
            (rejectionSum / weightSum) * 0.20).coerceIn(-1.0, 1.0)

        // Estrutura compara deslocamento dos topos/fundos e rompimento recente.
        val half = valid.size / 2
        val first = valid.take(half)
        val second = valid.takeLast(half)
        val scale = avgRange * 5.0
        val highShift = (second.maxOf { it.high } - first.maxOf { it.high }) / scale
        val lowShift = (second.minOf { it.low } - first.minOf { it.low }) / scale
        val swingStructure = ((highShift + lowShift) / 2.0).coerceIn(-1.0, 1.0)
        val last = valid.last()
        val prior = valid.dropLast(1).takeLast(6)
        val breakout = when {
            prior.isNotEmpty() && last.close > prior.maxOf { it.high } && last.close > last.open -> 1.0
            prior.isNotEmpty() && last.close < prior.minOf { it.low } && last.close < last.open -> -1.0
            else -> 0.0
        }
        val structure = (swingStructure * 0.75 + breakout * 0.25).coerceIn(-1.0, 1.0)

        // Aceleração compara o impulso curto atual com o impulso anterior.
        val previousCloses = closes.dropLast(3)
        val previousShort = if (previousCloses.size >= 4) {
            val n = minOf(3, previousCloses.size - 1)
            ((previousCloses.last() - previousCloses[previousCloses.size - 1 - n]) /
                (avgRange * n * 0.85)).coerceIn(-1.0, 1.0)
        } else 0.0
        val acceleration = (short - previousShort).coerceIn(-1.0, 1.0)

        // Quatro grupos independentes: impulso, anatomia, estrutura e aceleração.
        val score = (momentum * 0.36 + anatomy * 0.28 +
            structure * 0.22 + acceleration * 0.14).coerceIn(-1.0, 1.0)
        val groups = listOf(momentum, anatomy, structure, acceleration)
        val active = groups.filter { abs(it) >= 0.12 }
        val positive = active.count { it > 0.0 }
        val negative = active.count { it < 0.0 }
        // Um grupo isolado contra a direção não deve bloquear toda decisão.
        // O conflito só é considerado forte quando os lados têm peso semelhante
        // e a pontuação consolidada ainda não mostra vantagem suficiente.
        val conflict = positive > 0 && negative > 0 &&
            minOf(positive, negative) >= 2 && abs(score) < 0.22
        val agreement = if (active.isEmpty()) 0.0 else
            maxOf(positive, negative).toDouble() / active.size
        val confidence = (abs(score) * 0.55 + agreement * 0.45).coerceIn(0.0, 1.0)

        val direction = when {
            conflict -> NextMove.AGUARDAR
            score >= 0.13 && positive >= 2 && agreement >= 0.60 -> NextMove.SUBIR
            score <= -0.13 && negative >= 2 && agreement >= 0.60 -> NextMove.DESCER
            else -> NextMove.AGUARDAR
        }
        val strength = (abs(score) * 65.0 + agreement * 35.0)
            .toInt().coerceIn(0, 100)
        return CandleCentralAssessment(direction, score, strength, confidence,
            conflict, momentum, anatomy, structure, acceleration)
    }

    private fun result(score: Double, momentum: Double, anatomy: Double,
                       structure: Double, acceleration: Double,
                       conflict: Boolean): CandleCentralAssessment =
        CandleCentralAssessment(NextMove.AGUARDAR, score, 0, 0.0, conflict,
            momentum, anatomy, structure, acceleration)
}
