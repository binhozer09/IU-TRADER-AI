package com.iutraderai.analysis

/** Direção provável do próximo movimento, baseada nos dois analisadores visuais. */
enum class NextMove { POSSIVEL_SUBIR, POSSIVEL_DESCER, SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    val quality: Int,
    val reasons: List<String>,
    val detail: String,
    val alignedSamples: Int = 0,
    val totalSamples: Int = 0
)

/**
 * O bot recebe somente:
 * 1) tendência geral;
 * 2) movimento atual da linha de preço.
 *
 * A direção só é confirmada quando os dois analisadores concordam e a
 * concordância persiste em leituras recentes. Força fraca gera possibilidade,
 * nunca confirmação. Divergência ou leitura lateral mantém AGUARDAR.
 */
class NextMovePredictor(
    private val samplesRequired: Int = 4,
    private val sampleIntervalMs: Long = 200L,
    private val minAlignedSamples: Int = 3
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
            else -> 0
        }
        val movementSign = when (movement) {
            CandleDirection.ALTA -> 1
            CandleDirection.BAIXA -> -1
            else -> 0
        }

        val sample = if (trendSign != 0 && trendSign == movementSign) trendSign else 0
        if (lastSampleAt == Long.MIN_VALUE || nowMs - lastSampleAt >= sampleIntervalMs) {
            agreement.addLast(sample)
            while (agreement.size > samplesRequired) agreement.removeFirst()
            lastSampleAt = nowMs
        }

        fun waiting(reason: String) = NextMovePrediction(
            NextMove.AGUARDAR,
            0,
            listOf(reason),
            reason,
            agreement.count { it != 0 },
            agreement.size
        )

        if (trendSign == 0) return waiting("Aguardando tendência geral definida.")
        if (movementSign == 0) return waiting("Aguardando movimento atual claro.")
        if (trendSign != movementSign) {
            return waiting("Tendência geral e movimento atual divergem; aguardando alinhamento.")
        }

        val aligned = agreement.count { it == trendSign }
        val label = if (trendSign > 0) "SUBIR" else "DESCER"
        val confirmed = if (trendSign > 0) NextMove.SUBIR else NextMove.DESCER
        val possible = if (trendSign > 0) NextMove.POSSIVEL_SUBIR else NextMove.POSSIVEL_DESCER

        if (aligned < 2) {
            return waiting("Os dois analisadores concordam; aguardando persistência da leitura.")
        }

        val reasons = listOf(
            "Tendência geral: $label",
            "Movimento atual: $label",
            "Persistência: $aligned/${agreement.size} leituras",
            "Força da tendência: ${strength.name.lowercase()}"
        )

        if (strength == TrendStrength.FRACA || strength == TrendStrength.INDEFINIDA) {
            return NextMovePrediction(
                possible,
                0,
                reasons + "Força ainda insuficiente para confirmar entrada.",
                "POSSÍVEL ENTRADA: $label — os dois analisadores concordam, mas a força ainda é insuficiente.",
                aligned,
                agreement.size
            )
        }

        if (agreement.size < samplesRequired || aligned < minAlignedSamples) {
            return NextMovePrediction(
                possible,
                0,
                reasons,
                "POSSÍVEL ENTRADA: $label — confirmando a persistência dos dois analisadores ($aligned/${agreement.size}).",
                aligned,
                agreement.size
            )
        }

        val strengthBonus = if (strength == TrendStrength.FORTE) 12 else 6
        val quality = (70 + strengthBonus + (aligned * 3).coerceAtMost(12))
            .coerceAtMost(94)

        return NextMovePrediction(
            confirmed,
            quality,
            reasons,
            "ENTRADA CONFIRMADA: $label — tendência geral e movimento atual concordam de forma persistente.",
            aligned,
            agreement.size
        )
    }
}
