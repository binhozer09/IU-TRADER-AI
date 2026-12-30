package com.iutraderai.analysis

import kotlin.math.abs

/** Contexto congelado no instante em que o bot publica a entrada. */
data class OutcomeLearningSnapshot(
    val direction: NextMove,
    val score: Double,
    val momentum: Double,
    val anatomy: Double,
    val structure: Double,
    val acceleration: Double,
    val strength: Int,
    val confidence: Double
) {
    fun vector(): List<Double> = listOf(
        score.coerceIn(-1.0, 1.0),
        momentum.coerceIn(-1.0, 1.0),
        anatomy.coerceIn(-1.0, 1.0),
        structure.coerceIn(-1.0, 1.0),
        acceleration.coerceIn(-1.0, 1.0),
        (strength.coerceIn(0, 100) / 100.0),
        confidence.coerceIn(0.0, 1.0)
    )
}

data class OutcomeLearningSample(
    val snapshot: OutcomeLearningSnapshot,
    val wasCorrect: Boolean
)

/**
 * Memória adaptativa limitada: compara o contexto atual com resultados anteriores
 * da mesma direção. Só influencia após amostra mínima e nunca vence vetos de
 * conflito, candle em formação ou padrões de reversão.
 */
object OutcomeLearningEngine {
    const val MAX_SAMPLES = 250
    private const val MIN_NEIGHBORS = 5
    private const val MAX_NEIGHBORS = 30

    fun append(
        history: List<OutcomeLearningSample>,
        snapshot: OutcomeLearningSnapshot,
        wasCorrect: Boolean
    ): List<OutcomeLearningSample> =
        (history + OutcomeLearningSample(snapshot, wasCorrect)).takeLast(MAX_SAMPLES)

    /** Ajuste assinado no sentido da direção avaliada; limitado a +/- 0,12. */
    fun adjustment(
        current: OutcomeLearningSnapshot,
        history: List<OutcomeLearningSample>
    ): Double {
        if (current.direction == NextMove.AGUARDAR) return 0.0
        val target = current.vector()
        val neighbors = history.asSequence()
            .filter { it.snapshot.direction == current.direction }
            .map { sample ->
                val values = sample.snapshot.vector()
                val distance = target.indices.map { abs(target[it] - values[it]) }.average()
                val similarity = (1.0 - distance / 2.0).coerceIn(0.0, 1.0)
                sample to similarity
            }
            .filter { it.second >= 0.55 }
            .sortedByDescending { it.second }
            .take(MAX_NEIGHBORS)
            .toList()
        if (neighbors.size < MIN_NEIGHBORS) return 0.0

        var weightedWins = 0.0
        var totalWeight = 0.0
        neighbors.forEach { (sample, similarity) ->
            val weight = similarity * similarity
            if (sample.wasCorrect) weightedWins += weight
            totalWeight += weight
        }
        if (totalWeight <= 0.0) return 0.0
        val winRate = weightedWins / totalWeight
        // O ajuste é expresso no eixo global do score: SUBIR positivo,
        // DESCER negativo. Sem inverter DESCER, acertos de queda acabavam
        // aumentando o score e empurrando a próxima leitura para SUBIR.
        val directionalSign = if (current.direction == NextMove.SUBIR) 1.0 else -1.0
        val confidenceAdjustment = ((winRate - 0.5) * 0.24).coerceIn(-0.12, 0.12)
        return confidenceAdjustment * directionalSign
    }
}
