package com.iutraderai.analysis

/** Previsor dos dois sinais, com aviso provisório antes da confirmação. */
enum class NextMove { POSSIVEL_SUBIR, POSSIVEL_DESCER, SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(val direction: NextMove, val quality: Int, val reasons: List<String>, val detail: String, val alignedSamples: Int = 0, val totalSamples: Int = 0)

class NextMovePredictor(private val samplesRequired: Int = 6, private val sampleIntervalMs: Long = 200L, private val minAlignedSamples: Int = 5) {
    private val agreement = ArrayDeque<Int>()
    private var lastSampleAt = Long.MIN_VALUE
    @Synchronized fun reset() { agreement.clear(); lastSampleAt = Long.MIN_VALUE }

    @Synchronized fun evaluate(trend: Trend, movement: CandleDirection?, strength: TrendStrength, nowMs: Long): NextMovePrediction {
        val trendSign = when (trend) { Trend.ALTA -> 1; Trend.BAIXA -> -1; else -> 0 }
        val movementSign = when (movement) { CandleDirection.ALTA -> 1; CandleDirection.BAIXA -> -1; else -> 0 }
        val sample = if (trendSign != 0 && trendSign == movementSign) trendSign else 0
        if (lastSampleAt == Long.MIN_VALUE || nowMs - lastSampleAt >= sampleIntervalMs) {
            agreement.addLast(sample); while (agreement.size > samplesRequired) agreement.removeFirst(); lastSampleAt = nowMs
        }
        fun wait(reason: String) = NextMovePrediction(NextMove.AGUARDAR, 0, listOf(reason), reason, agreement.count { it != 0 }, agreement.size)
        if (trendSign == 0) return wait("Aguardando tendência geral definida.")
        if (movementSign == 0) return wait("Aguardando movimento atual claro.")
        if (trendSign != movementSign) return wait("Tendência e movimento divergem; aguardando alinhamento.")

        val aligned = agreement.count { it == trendSign }
        val confirmed = if (trendSign > 0) NextMove.SUBIR else NextMove.DESCER
        val possible = if (trendSign > 0) NextMove.POSSIVEL_SUBIR else NextMove.POSSIVEL_DESCER
        val label = if (trendSign > 0) "SUBIR" else "DESCER"
        if (aligned < 2) return wait("Sinais alinhados; aguardando mais uma leitura para possível entrada.")
        if (strength == TrendStrength.FRACA || strength == TrendStrength.INDEFINIDA) {
            return NextMovePrediction(possible, 0, listOf("Tendência e movimento apontam $label", "Força da tendência ainda insuficiente"), "POSSÍVEL ENTRADA: $label — tendência ainda fraca; confirmando.", aligned, agreement.size)
        }
        if (agreement.size < samplesRequired || aligned < minAlignedSamples) {
            return NextMovePrediction(possible, 0, listOf("Tendência e movimento apontam $label", "Persistência: $aligned/${agreement.size}"), "POSSÍVEL ENTRADA: $label — confirmando $aligned/${agreement.size} leituras.", aligned, agreement.size)
        }
        val bonus = if (strength == TrendStrength.FORTE) 12 else 6
        val quality = (70 + bonus + (aligned * 2).coerceAtMost(16)).coerceAtMost(94)
        return NextMovePrediction(confirmed, quality, listOf("Tendência geral: $label", "Movimento atual: $label", "Persistência: $aligned/${agreement.size} leituras"), "ENTRADA CONFIRMADA: $label — os dois analisadores concordam.", aligned, agreement.size)
    }
}
