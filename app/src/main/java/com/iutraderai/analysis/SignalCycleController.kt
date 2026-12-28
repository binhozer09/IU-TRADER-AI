package com.iutraderai.analysis

import kotlin.math.max

/**
 * Ciclo silencioso de validação. Os preços são coordenadas normalizadas
 * extraídas dos candles visíveis, não cotações reais da corretora.
 */
class SignalCycleController(
    private val validationTimeoutMs: Long = 20_000L,
    private val publicSignalDurationMs: Long = 3_000L
) {
    enum class EventType {
        CANDIDATE_STARTED, CANDIDATE_MISSED, CANDIDATE_TIMED_OUT,
        SIGNAL_PUBLISHED, SIGNAL_EXPIRED, VALIDATED_WITHOUT_SIGNAL
    }

    data class Event(
        val type: EventType,
        val direction: NextMove? = null,
        val anchor: Double? = null,
        val price: Double? = null,
        val threshold: Double? = null,
        val prediction: NextMovePrediction? = null
    )

    private data class Candidate(
        val direction: NextMove,
        val anchor: Double,
        val threshold: Double,
        val startedAt: Long
    )

    private var candidate: Candidate? = null
    private var publicUntil = 0L

    @Synchronized
    fun update(
        internalPrediction: NextMovePrediction,
        currentPrediction: NextMovePrediction,
        candles: List<Candle>,
        now: Long
    ): Event? {
        if (publicUntil > 0L) {
            if (now < publicUntil) return null
            publicUntil = 0L
            return Event(EventType.SIGNAL_EXPIRED)
        }
        if (candles.size < 9) return null

        val price = candles.last().close
        if (!price.isFinite()) return null
        val active = candidate
        if (active == null) {
            if (internalPrediction.direction == NextMove.AGUARDAR) return null
            val avgRange = candles.takeLast(12)
                .map { (it.high - it.low).coerceAtLeast(0.0001) }
                .average().coerceAtLeast(0.0001)
            val threshold = max(avgRange * 0.08, 0.001)
            candidate = Candidate(internalPrediction.direction, price, threshold, now)
            return Event(EventType.CANDIDATE_STARTED, internalPrediction.direction, price, price, threshold)
        }

        if (now - active.startedAt >= validationTimeoutMs) {
            candidate = null
            return Event(EventType.CANDIDATE_TIMED_OUT, active.direction, active.anchor, price, active.threshold)
        }

        val favorable = when (active.direction) {
            NextMove.SUBIR -> price >= active.anchor + active.threshold
            NextMove.DESCER -> price <= active.anchor - active.threshold
            NextMove.AGUARDAR -> false
        }
        val invalidated = when (active.direction) {
            NextMove.SUBIR -> price <= active.anchor - active.threshold * 1.5
            NextMove.DESCER -> price >= active.anchor + active.threshold * 1.5
            NextMove.AGUARDAR -> true
        }
        if (invalidated) {
            candidate = null
            return Event(EventType.CANDIDATE_MISSED, active.direction, active.anchor, price, active.threshold)
        }
        if (!favorable) return null

        candidate = null
        // A leitura atual precisa continuar confirmando a direção original.
        if (currentPrediction.direction != active.direction) {
            return Event(EventType.VALIDATED_WITHOUT_SIGNAL, active.direction, active.anchor, price, active.threshold)
        }
        publicUntil = now + publicSignalDurationMs
        return Event(EventType.SIGNAL_PUBLISHED, active.direction, active.anchor, price, active.threshold, currentPrediction)
    }

    /** Compatibilidade para chamadas antigas e testes. */
    @Synchronized
    fun update(prediction: NextMovePrediction, candles: List<Candle>, now: Long): Event? =
        update(prediction, prediction, candles, now)

    /** Texto curto da etapa real do ciclo, para a janela flutuante. */
    @Synchronized
    fun progressMessage(internalPrediction: NextMovePrediction): String? {
        val active = candidate
        if (active != null) {
            val label = if (active.direction == NextMove.SUBIR) "SUBIDA" else "DESCIDA"
            return "PONTO DE ENTRADA MARCADO\nVerificando se o preço confirma a $label."
        }
        if (publicUntil > 0L) return null // Não sobrescreve o sinal público durante seus 3 segundos.
        return when (internalPrediction.direction) {
            NextMove.SUBIR -> "GERANDO PREVISÃO INTERNA\nPossível movimento de alta; aguardando confirmação."
            NextMove.DESCER -> "GERANDO PREVISÃO INTERNA\nPossível movimento de baixa; aguardando confirmação."
            NextMove.AGUARDAR -> "ANALISANDO O GRÁFICO\nProcurando uma nova oportunidade de entrada."
        }
    }

    @Synchronized
    fun reset() {
        candidate = null
        publicUntil = 0L
    }
}
