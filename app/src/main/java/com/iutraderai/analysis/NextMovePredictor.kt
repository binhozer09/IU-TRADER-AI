package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.max

enum class NextMove { SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    /** Índice de qualidade dos sinais observados; não representa chance estatística. */
    val quality: Int,
    val reasons: List<String>,
    val detail: String
)

/**
 * Estimador heurístico independente para o próximo movimento visível.
 * Usa somente candles detectados na tela; os preços são normalizados e não
 * são cotações reais. Não envia ordens e não promete prever o mercado.
 */
object NextMovePredictor {
    private const val MIN_CANDLES = 8

    fun evaluate(candles: List<Candle>, reading: Reading? = null): NextMovePrediction {
        if (candles.size < MIN_CANDLES) {
            return NextMovePrediction(
                NextMove.AGUARDAR, 0,
                listOf("Aguardando pelo menos $MIN_CANDLES candles válidos"),
                "Poucos candles para avaliar continuação ou reversão."
            )
        }

        val recent = candles.takeLast(10)
        val last = recent.last()
        val ranges = recent.map { max(it.high - it.low, 0.0001) }
        val avgRange = ranges.average().coerceAtLeast(0.0001)

        // Momentum de fechamento em relação à amplitude típica dos candles.
        val momentumRaw = (recent.last().close - recent.first().close) /
            (avgRange * (recent.size - 1))
        val momentum = momentumRaw.coerceIn(-1.0, 1.0)

        // Direção recente com peso maior para os candles mais novos.
        val weightedBodies = recent.takeLast(5).mapIndexed { index, candle ->
            val range = max(candle.high - candle.low, 0.0001)
            val body = ((candle.close - candle.open) / range).coerceIn(-1.0, 1.0)
            body * (index + 1)
        }
        val bodyMomentum = (weightedBodies.sum() / 15.0).coerceIn(-1.0, 1.0)

        // Rejeição de preço: pavio inferior longo favorece reação para cima;
        // pavio superior longo favorece reação para baixo.
        val candleRange = max(last.high - last.low, 0.0001)
        val upperWick = (last.high - max(last.open, last.close)).coerceAtLeast(0.0) / candleRange
        val lowerWick = (minOf(last.open, last.close) - last.low).coerceAtLeast(0.0) / candleRange
        val closePosition = ((last.close - last.low) / candleRange).coerceIn(0.0, 1.0)
        var rejection = 0.0
        if (lowerWick >= 0.42 && closePosition >= 0.62) rejection += 0.65
        if (upperWick >= 0.42 && closePosition <= 0.38) rejection -= 0.65

        // Um candle contrário com corpo crescente pode sinalizar perda de força.
        val previous = recent[recent.lastIndex - 1]
        val previousRange = max(previous.high - previous.low, 0.0001)
        val lastBody = abs(last.close - last.open) / candleRange
        val previousBody = abs(previous.close - previous.open) / previousRange
        if (last.direction != previous.direction && lastBody > previousBody * 1.15) {
            rejection += if (last.direction == CandleDirection.ALTA) 0.25 else -0.25
        }

        var indicatorVote = 0.0
        val indicators = reading?.indicators
        if (indicators != null) {
            val fast = indicators.emaFast
            val slow = indicators.emaSlow
            if (fast != null && slow != null && abs(fast - slow) > avgRange * 0.03) {
                indicatorVote += if (fast > slow) 0.35 else -0.35
            }
            indicators.rsi?.let { rsi ->
                if (rsi <= 30.0) indicatorVote += 0.25
                if (rsi >= 70.0) indicatorVote -= 0.25
            }
        }

        val score = (momentum * 0.34 + bodyMomentum * 0.36 +
            rejection.coerceIn(-1.0, 1.0) * 0.20 +
            indicatorVote.coerceIn(-0.6, 0.6) * 0.10).coerceIn(-1.0, 1.0)

        val reasons = mutableListOf<String>()
        reasons += when {
            momentum > 0.18 -> "Momentum recente aponta para cima"
            momentum < -0.18 -> "Momentum recente aponta para baixo"
            else -> "Momentum sem direção dominante"
        }
        reasons += when {
            bodyMomentum > 0.18 -> "Corpos recentes mostram pressão compradora"
            bodyMomentum < -0.18 -> "Corpos recentes mostram pressão vendedora"
            else -> "Força dos candles recentes está equilibrada"
        }
        if (rejection > 0.25) reasons += "Pavio inferior sugere rejeição de preços baixos"
        if (rejection < -0.25) reasons += "Pavio superior sugere rejeição de preços altos"
        val rsi = indicators?.rsi
        if (rsi != null) reasons += "RSI observado: ${"%.0f".format(rsi)}"

        val direction = when {
            score >= 0.28 -> NextMove.SUBIR
            score <= -0.28 -> NextMove.DESCER
            else -> NextMove.AGUARDAR
        }
        val quality = if (direction == NextMove.AGUARDAR) {
            (35 + abs(score) * 35).toInt().coerceIn(35, 55)
        } else {
            (50 + abs(score) * 35).toInt().coerceIn(50, 85)
        }
        val detail = when (direction) {
            NextMove.SUBIR -> "Sinais favorecem reação/continuação de alta; aguarde confirmação no próximo candle."
            NextMove.DESCER -> "Sinais favorecem reação/continuação de baixa; aguarde confirmação no próximo candle."
            NextMove.AGUARDAR -> "Sinais mistos ou fracos. Não há direção suficientemente clara."
        }
        return NextMovePrediction(direction, quality, reasons.take(4), detail)
    }
}
