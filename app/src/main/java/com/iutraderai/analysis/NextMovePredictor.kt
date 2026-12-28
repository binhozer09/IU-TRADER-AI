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

/** Integra candles fechados com a leitura do motor Expert/TwoScale da 1.7. */
object NextMovePredictor {
    private const val MIN_CANDLES = 8

    fun evaluate(candles: List<Candle>, reading: Reading? = null): NextMovePrediction {
        if (candles.size < MIN_CANDLES) return NextMovePrediction(
            NextMove.AGUARDAR, 0, listOf("Aguardando pelo menos $MIN_CANDLES candles fechados válidos"),
            "Dados insuficientes para avaliar o próximo movimento."
        )

        val recent = candles.takeLast(12)
        val last = recent.last()
        val avgRange = recent.map { max(it.high - it.low, 0.0001) }.average().coerceAtLeast(0.0001)
        val momentum = ((recent.last().close - recent.first().close) /
            (avgRange * (recent.size - 1))).coerceIn(-1.0, 1.0)

        val weightedBodies = recent.takeLast(5).mapIndexed { index, candle ->
            val range = max(candle.high - candle.low, 0.0001)
            ((candle.close - candle.open) / range).coerceIn(-1.0, 1.0) * (index + 1)
        }
        val bodyMomentum = (weightedBodies.sum() / 15.0).coerceIn(-1.0, 1.0)

        val candleRange = max(last.high - last.low, 0.0001)
        val upperWick = (last.high - max(last.open, last.close)).coerceAtLeast(0.0) / candleRange
        val lowerWick = (minOf(last.open, last.close) - last.low).coerceAtLeast(0.0) / candleRange
        val closePosition = ((last.close - last.low) / candleRange).coerceIn(0.0, 1.0)
        var rejection = 0.0
        if (lowerWick >= 0.42 && closePosition >= 0.62) rejection += 0.65
        if (upperWick >= 0.42 && closePosition <= 0.38) rejection -= 0.65

        val previous = recent[recent.lastIndex - 1]
        val previousRange = max(previous.high - previous.low, 0.0001)
        val lastBody = abs(last.close - last.open) / candleRange
        val previousBody = abs(previous.close - previous.open) / previousRange
        if (last.direction != previous.direction && lastBody > previousBody * 1.15) {
            rejection += if (last.direction == CandleDirection.ALTA) 0.25 else -0.25
        }

        val indicators = reading?.indicators
        var indicatorVote = 0.0
        if (indicators != null) {
            val fast = indicators.emaFast
            val slow = indicators.emaSlow
            if (fast != null && slow != null && abs(fast - slow) > avgRange * 0.03) {
                indicatorVote += if (fast > slow) 0.35 else -0.35
            }
            indicators.macdHistogram?.let { indicatorVote += if (it > 0) 0.15 else if (it < 0) -0.15 else 0.0 }
            indicators.rsi?.let {
                if (it <= 30.0) indicatorVote += 0.15
                if (it >= 70.0) indicatorVote -= 0.15
            }
        }

        // A pontuação/tendência abaixo vêm do Expert + TwoScale da versão 1.7.
        val expertScore = reading?.score?.coerceIn(-1.0, 1.0) ?: 0.0
        val trendVote = when (reading?.trend) {
            Trend.ALTA -> 0.20
            Trend.BAIXA -> -0.20
            else -> 0.0
        }
        val lateralPenalty = if (reading?.regime == MarketRegime.LATERAL) 0.78 else 1.0
        val score = ((momentum * 0.22) + (bodyMomentum * 0.22) +
            (rejection.coerceIn(-1.0, 1.0) * 0.12) +
            (indicatorVote.coerceIn(-0.6, 0.6) * 0.10) +
            (expertScore * 0.26) + (trendVote * 0.08))
            .coerceIn(-1.0, 1.0) * lateralPenalty

        val reasons = mutableListOf<String>()
        reasons += when {
            momentum > 0.18 -> "Momentum recente aponta para cima"
            momentum < -0.18 -> "Momentum recente aponta para baixo"
            else -> "Momentum sem direção dominante"
        }
        reasons += when {
            bodyMomentum > 0.18 -> "Candles recentes mostram pressão compradora"
            bodyMomentum < -0.18 -> "Candles recentes mostram pressão vendedora"
            else -> "Força dos candles recentes está equilibrada"
        }
        if (reading != null) {
            reasons += "Motor Expert: ${reading.trend.name} (força ${reading.strength.name.lowercase()})"
            indicators?.rsi?.let { reasons += "RSI: ${"%.0f".format(it)}" }
        }
        if (rejection > 0.25) reasons += "Pavio inferior indica rejeição de preços baixos"
        if (rejection < -0.25) reasons += "Pavio superior indica rejeição de preços altos"

        val confidence = reading?.confidence ?: 0.0
        val direction = when {
            abs(score) < 0.30 -> NextMove.AGUARDAR
            reading != null && confidence < 0.28 -> NextMove.AGUARDAR
            reading?.regime == MarketRegime.LATERAL && abs(score) < 0.43 -> NextMove.AGUARDAR
            score >= 0.30 -> NextMove.SUBIR
            score <= -0.30 -> NextMove.DESCER
            else -> NextMove.AGUARDAR
        }
        val quality = if (direction == NextMove.AGUARDAR) {
            (30 + abs(score) * 30).toInt().coerceIn(30, 55)
        } else {
            (48 + abs(score) * 28 + confidence * 9).toInt().coerceIn(48, 82)
        }
        val detail = when (direction) {
            NextMove.SUBIR -> "O conjunto de sinais favorece alta. Aguarde confirmação do movimento."
            NextMove.DESCER -> "O conjunto de sinais favorece baixa. Aguarde confirmação do movimento."
            NextMove.AGUARDAR -> "Sinais mistos, fracos ou mercado lateral. Melhor aguardar."
        }
        return NextMovePrediction(direction, quality, reasons.take(4), detail)
    }
}
