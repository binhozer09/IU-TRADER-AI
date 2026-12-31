package com.iutraderai.analysis

/**
 * Previsor baseado somente nos dois analisadores: tendência geral e
 * movimento atual da linha de preço. Usa uma janela de confirmações para
 * filtrar oscilações isoladas. Qualidade representa consistência do sinal,
 * não probabilidade estatística de acerto.
 */
enum class NextMove { SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    val quality: Int,
    val reasons: List<String>,
    val detail: String
)

class NextMovePredictor(
    private val samplesRequired: Int = 8,
    private val sampleIntervalMs: Long = 150L,
    private val minAlignedSamples: Int = 7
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
        if (trendSign == 0) return wait("Aguardando tendência geral definida.")
        if (movementSign == 0) return wait("Aguardando movimento atual claro.")
        if (trendSign != movementSign) {
            return wait("Tendência e movimento divergem; aguardando alinhamento.")
        }
        if (strength == TrendStrength.FRACA || strength == TrendStrength.INDEFINIDA) {
            return wait("Tendência sem força suficiente para confirmar a previsão.")
        }

        val alignedSamples = agreement.count { it == trendSign }
        if (agreement.size < samplesRequired || alignedSamples < minAlignedSamples) {
            return wait("Confirmando persistência: ${alignedSamples} de ${agreement.size} leituras alinhadas.")
        }

        val direction = if (trendSign > 0) NextMove.SUBIR else NextMove.DESCER
        val strengthBonus = if (strength == TrendStrength.FORTE) 12 else 6
        val consistency = (alignedSamples * 2).coerceAtMost(16)
        val quality = (70 + strengthBonus + consistency).coerceAtMost(94)
        val label = if (direction == NextMove.SUBIR) "SUBIR" else "DESCER"
        val trendLabel = if (trendSign > 0) "ALTA" else "BAIXA"
        return NextMovePrediction(
            direction,
            quality,
            listOf(
                "Tendência geral: $trendLabel",
                "Movimento atual: $label",
                "Persistência: ${alignedSamples}/${agreement.size} leituras"
            ),
            "PREVISÃO: $label — os dois analisadores concordam e mantêm a direção."
        )
    }
}
