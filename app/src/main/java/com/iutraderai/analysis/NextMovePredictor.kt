package com.iutraderai.analysis

/**
 * Previsor baseado exclusivamente nos dois analisadores da janela:
 * tendência geral e movimento atual (linha de preço subindo/descendo).
 * Não recebe imagens de referência, altura de candle, indicadores extras
 * ou padrões visuais. A qualidade é força/concordância dos sinais, não
 * probabilidade estatística de acerto.
 */
enum class NextMove { SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    val quality: Int,
    val reasons: List<String>,
    val detail: String
)

class NextMovePredictor(
    private val samplesRequired: Int = 4,
    private val sampleIntervalMs: Long = 150L
) {
    private val agreement = ArrayDeque<Int>()
    private var lastSampleAt = Long.MIN_VALUE

    @Synchronized
    fun reset() {
        agreement.clear()
        lastSampleAt = Long.MIN_VALUE
    }

    @Synchronized
    fun evaluate(
        trend: Trend,
        movement: CandleDirection?,
        strength: TrendStrength,
        nowMs: Long
    ): NextMovePrediction {
        val trendSign = when (trend) {
            Trend.ALTA -> 1
            Trend.BAIXA -> -1
            Trend.LATERAL, Trend.INSUFICIENTE -> 0
        }
        val movementSign = when (movement) {
            CandleDirection.ALTA -> 1
            CandleDirection.BAIXA -> -1
            CandleDirection.NEUTRO, null -> 0
        }
        val sample = if (trendSign != 0 && trendSign == movementSign) trendSign else 0
        if (lastSampleAt == Long.MIN_VALUE || nowMs - lastSampleAt >= sampleIntervalMs) {
            agreement.addLast(sample)
            while (agreement.size > samplesRequired) agreement.removeFirst()
            lastSampleAt = nowMs
        }

        fun wait(reason: String) = NextMovePrediction(
            NextMove.AGUARDAR, 0, listOf(reason), reason
        )
        if (trendSign == 0) return wait("Aguardando uma tendência geral definida.")
        if (movementSign == 0) return wait("Tendência identificada; aguardando o movimento atual.")
        if (trendSign != movementSign) {
            return wait("Tendência e movimento estão em conflito; o bot não força uma previsão.")
        }
        if (strength == TrendStrength.FRACA || strength == TrendStrength.INDEFINIDA) {
            return wait("Tendência fraca; aguardando força e confirmação do movimento.")
        }
        val alignedSamples = agreement.count { it == trendSign }
        if (agreement.size < samplesRequired || alignedSamples < samplesRequired) {
            return wait("Tendência e movimento concordam, mas o bot ainda está confirmando a continuidade.")
        }
        val direction = if (trendSign > 0) NextMove.SUBIR else NextMove.DESCER
        val strengthBonus = if (strength == TrendStrength.FORTE) 18 else 10
        val quality = (65 + strengthBonus + alignedSamples * 2).coerceAtMost(91)
        val directionLabel = if (direction == NextMove.SUBIR) "SUBIR" else "DESCER"
        val trendLabel = if (trendSign > 0) "ALTA" else "BAIXA"
        return NextMovePrediction(
            direction, quality,
            listOf("Tendência geral: $trendLabel", "Movimento atual: $directionLabel",
                "Concordância mantida em $alignedSamples leituras"),
            "PREVISÃO: $directionLabel — tendência e movimento estão alinhados e persistentes."
        )
    }
}
