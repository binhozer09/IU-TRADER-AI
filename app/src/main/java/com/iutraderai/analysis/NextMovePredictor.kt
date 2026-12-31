package com.iutraderai.analysis

import kotlin.math.abs

/** Leitura objetiva dos últimos candles detectados no gráfico. */
data class CandleEvidence(
    val direction: CandleDirection,
    val quality: Int,
    val candlesUsed: Int,
    val detail: String
)

/**
 * Resume os quatro candles mais recentes usando direção, corpo e pavios.
 * Os valores OHLC são normalizados pelo detector; não são cotações reais.
 */
object CandlePatternAnalyzer {
    fun analyze(candles: List<Candle>): CandleEvidence? {
        val recent = candles.takeLast(4)
        if (recent.size < 4) return null

        var bullish = 0
        var bearish = 0
        var signedWeight = 0.0
        var totalWeight = 0.0

        for (c in recent) {
            val range = (c.high - c.low).coerceAtLeast(0.000001)
            val body = abs(c.close - c.open)
            val bodyRatio = (body / range).coerceIn(0.0, 1.0)
            val upperWick = (c.high - maxOf(c.open, c.close)).coerceAtLeast(0.0)
            val lowerWick = (minOf(c.open, c.close) - c.low).coerceAtLeast(0.0)
            val direction = when {
                c.close > c.open -> 1
                c.close < c.open -> -1
                else -> 0
            }
            if (direction > 0) bullish++
            if (direction < 0) bearish++

            // Corpo maior pesa mais; pavio contrário reduz a força do candle.
            val adverseWick = if (direction > 0) upperWick else lowerWick
            val wickPenalty = (1.0 - (adverseWick / range).coerceIn(0.0, 0.75) * 0.65)
            val weight = (0.15 + bodyRatio) * wickPenalty
            signedWeight += direction * weight
            totalWeight += weight
        }

        if (totalWeight <= 0.0) return null
        val score = signedWeight / totalWeight
        val direction = when {
            bullish >= 3 && score >= 0.32 -> CandleDirection.ALTA
            bearish >= 3 && score <= -0.32 -> CandleDirection.BAIXA
            else -> CandleDirection.NEUTRO
        }
        if (direction == CandleDirection.NEUTRO) {
            return CandleEvidence(direction, 0, recent.size,
                "Candles sem sequência clara: $bullish de alta e $bearish de baixa.")
        }
        val quality = (55 + abs(score) * 40 + (maxOf(bullish, bearish) - 3) * 3)
            .toInt().coerceIn(55, 95)
        val label = if (direction == CandleDirection.ALTA) "alta" else "baixa"
        return CandleEvidence(direction, quality, recent.size,
            "Sequência de $label: ${maxOf(bullish, bearish)}/4 candles; corpo e pavios considerados.")
    }
}

/** Previsor dos três sinais, com aviso provisório antes da confirmação. */
enum class NextMove { POSSIVEL_SUBIR, POSSIVEL_DESCER, SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    val quality: Int,
    val reasons: List<String>,
    val detail: String,
    val alignedSamples: Int = 0,
    val totalSamples: Int = 0
)

class NextMovePredictor(
    private val samplesRequired: Int = 4,
    private val sampleIntervalMs: Long = 200L,
    private val minAlignedSamples: Int = 3
) {
    private val agreement = ArrayDeque<Int>()
    private var lastSampleAt = Long.MIN_VALUE

    @Synchronized fun reset() {
        agreement.clear()
        lastSampleAt = Long.MIN_VALUE
    }

    /** Compatibilidade dos testes/fluxos antigos de dois sinais. */
    @Synchronized fun evaluate(
        trend: Trend,
        movement: CandleDirection?,
        strength: TrendStrength,
        nowMs: Long
    ): NextMovePrediction = evaluateInternal(trend, movement, strength, nowMs, null, false)

    /** Caminho usado pela captura: exige concordância também dos candles. */
    @Synchronized fun evaluate(
        trend: Trend,
        movement: CandleDirection?,
        strength: TrendStrength,
        nowMs: Long,
        candleEvidence: CandleEvidence?
    ): NextMovePrediction = evaluateInternal(trend, movement, strength, nowMs, candleEvidence, true)

    private fun evaluateInternal(
        trend: Trend,
        movement: CandleDirection?,
        strength: TrendStrength,
        nowMs: Long,
        candleEvidence: CandleEvidence?,
        requireCandles: Boolean
    ): NextMovePrediction {
        val trendSign = when (trend) { Trend.ALTA -> 1; Trend.BAIXA -> -1; else -> 0 }
        val movementSign = when (movement) { CandleDirection.ALTA -> 1; CandleDirection.BAIXA -> -1; else -> 0 }
        val candleSign = when (candleEvidence?.direction) {
            CandleDirection.ALTA -> 1
            CandleDirection.BAIXA -> -1
            else -> 0
        }
        val sample = if (trendSign != 0 && trendSign == movementSign &&
            (!requireCandles || (candleSign != 0 && candleSign == trendSign))) trendSign else 0

        if (lastSampleAt == Long.MIN_VALUE || nowMs - lastSampleAt >= sampleIntervalMs) {
            agreement.addLast(sample)
            while (agreement.size > samplesRequired) agreement.removeFirst()
            lastSampleAt = nowMs
        }

        fun wait(reason: String) = NextMovePrediction(
            NextMove.AGUARDAR, 0, listOf(reason), reason,
            agreement.count { it != 0 }, agreement.size
        )

        if (trendSign == 0) return wait("Aguardando tendência geral definida.")
        if (movementSign == 0) return wait("Aguardando movimento atual claro.")
        if (trendSign != movementSign) return wait("Tendência e movimento divergem; aguardando alinhamento.")
        if (requireCandles && candleEvidence == null) {
            return wait("Aguardando leitura de pelo menos quatro candles.")
        }
        if (requireCandles && candleSign == 0) {
            return wait("Candles sem sequência clara; aguardando confirmação visual.")
        }
        if (requireCandles && candleSign != trendSign) {
            return wait("Candles divergem da tendência e do movimento atual; aguardando.")
        }

        val aligned = agreement.count { it == trendSign }
        val confirmed = if (trendSign > 0) NextMove.SUBIR else NextMove.DESCER
        val possible = if (trendSign > 0) NextMove.POSSIVEL_SUBIR else NextMove.POSSIVEL_DESCER
        val label = if (trendSign > 0) "SUBIR" else "DESCER"

        if (aligned < 2) return wait("Os três sinais estão alinhados; aguardando mais uma leitura para possível entrada.")
        if (strength == TrendStrength.FRACA || strength == TrendStrength.INDEFINIDA) {
            return NextMovePrediction(
                possible, 0,
                listOf("Tendência e movimento apontam $label", "Candles confirmam: ${candleEvidence?.detail}", "Força da tendência ainda insuficiente"),
                "POSSÍVEL ENTRADA: $label — candles e analisadores concordam; confirmando.",
                aligned, agreement.size
            )
        }
        if (agreement.size < samplesRequired || aligned < minAlignedSamples) {
            return NextMovePrediction(
                possible, 0,
                listOf("Tendência geral: $label", "Movimento atual: $label", "Candles: ${candleEvidence?.detail}", "Persistência: $aligned/${agreement.size}"),
                "POSSÍVEL ENTRADA: $label — confirmando os três sinais ($aligned/${agreement.size} leituras).",
                aligned, agreement.size
            )
        }
        val bonus = if (strength == TrendStrength.FORTE) 12 else 6
        val candleBonus = ((candleEvidence?.quality ?: 0) / 10).coerceIn(0, 9)
        val quality = (70 + bonus + (aligned * 2).coerceAtMost(16) + candleBonus).coerceAtMost(96)
        val reasons = mutableListOf(
            "Tendência geral: $label",
            "Movimento atual: $label",
            "Candles: ${candleEvidence?.detail}",
            "Persistência: $aligned/${agreement.size} leituras"
        )
        return NextMovePrediction(
            confirmed, quality, reasons,
            "ENTRADA CONFIRMADA: $label — tendência, movimento e candles concordam.",
            aligned, agreement.size
        )
    }
}
