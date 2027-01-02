package com.iutraderai.analysis

/** Direção provável do próximo movimento, baseada nos dois analisadores visuais. */
enum class NextMove { POSSIVEL_SUBIR, POSSIVEL_DESCER, SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    val quality: Int,
    val reasons: List<String>,
    val detail: String,
    val alignedSamples: Int = 0,
    val totalSamples: Int = 0,
    val horizonSeconds: Int = 30,
    val blockedByLearning: Boolean = false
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
    private val samplesRequired: Int = 2,
    private val sampleIntervalMs: Long = 200L,
    private val minAlignedSamples: Int = 2
) {
    private val agreement = ArrayDeque<Int>()
    private var lastSampleAt = Long.MIN_VALUE
    private data class OutcomeStats(var wins: Int = 0, var losses: Int = 0)
    private val learned = mutableMapOf<String, OutcomeStats>()

    private fun learningKey(trend: Trend, movement: CandleDirection?, strength: TrendStrength): String =
        "${trend.name}|${movement?.name ?: "NONE"}|${strength.name}"

    /** Aprende se a previsão de SUBIR/DESCER se confirmou ao fim dos 30 segundos. */
    @Synchronized
    fun recordOutcome(trend: Trend, movement: CandleDirection?, strength: TrendStrength, won: Boolean) {
        val stats = learned.getOrPut(learningKey(trend, movement, strength)) { OutcomeStats() }
        if (won) stats.wins++ else stats.losses++
    }

    /** Formato compacto e local para persistir o aprendizado entre sessões. */
    @Synchronized
    fun exportLearning(): String = learned.entries.joinToString(";") { (key, stats) ->
        "$key|${stats.wins}|${stats.losses}"
    }

    @Synchronized
    fun restoreLearning(raw: String) {
        learned.clear()
        raw.split(";").forEach { row ->
            val parts = row.split("|")
            if (parts.size == 5) {
                val wins = parts[3].toIntOrNull() ?: 0
                val losses = parts[4].toIntOrNull() ?: 0
                if (wins >= 0 && losses >= 0 && wins + losses > 0) {
                    learned["${parts[0]}|${parts[1]}|${parts[2]}"] = OutcomeStats(wins, losses)
                }
            }
        }
    }

    @Synchronized
    fun reset() {
        agreement.clear()
        lastSampleAt = Long.MIN_VALUE
    }

    /** Apaga padrões positivos e negativos, mantendo o preditor pronto para reaprender. */
    @Synchronized
    fun resetLearning() {
        learned.clear()
        reset()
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
                "POSSÍVEL PREVISÃO PARA 30s: $label — os dois analisadores concordam, mas a força ainda é insuficiente para estimar o fechamento.",
                aligned,
                agreement.size
            )
        }

        if (agreement.size < samplesRequired || aligned < minAlignedSamples) {
            return NextMovePrediction(
                possible,
                0,
                reasons,
                "POSSÍVEL PREVISÃO PARA 30s: $label — confirmando se o movimento deve continuar ($aligned/${agreement.size}).",
                aligned,
                agreement.size
            )
        }

        val stats = learned[learningKey(trend, movement, strength)]
        val observed = (stats?.wins ?: 0) + (stats?.losses ?: 0)
        val winRate = if (observed > 0) (stats!!.wins.toDouble() / observed) else 0.5

        // Um único erro bloqueia permanentemente esta combinação aprendida.
        // Acertos não prendem o bot a esse padrão: ele continua avaliando
        // combinações novas normalmente, mas nunca reutiliza uma combinação
        // que já tenha produzido erro.
        if (stats != null && stats.losses > 0) {
            return NextMovePrediction(
                possible, 0,
                reasons + "Aprendizado: ${stats.wins} acertos e ${stats.losses} erros neste padrão.",
                "PREVISÃO PARA 30s INDEFINIDA: este padrão já produziu erro; o bot não vai repetir essa combinação e continuará procurando outros padrões.",
                aligned, agreement.size,
                blockedByLearning = true
            )
        }

        val strengthBonus = if (strength == TrendStrength.FORTE) 12 else 6
        val learningBonus = if (observed >= 5 && winRate >= 0.65) 5 else 0
        val quality = (70 + strengthBonus + (aligned * 3).coerceAtMost(12) + learningBonus)
            .coerceAtMost(96)

        return NextMovePrediction(
            confirmed,
            quality,
            reasons,
            "PREVISÃO PARA 30s: $label — os dois analisadores concordam de forma persistente; o bot estima que o preço termine ${if (trendSign > 0) "acima" else "abaixo"} do valor de entrada.",
            aligned,
            agreement.size
        )
    }
}
