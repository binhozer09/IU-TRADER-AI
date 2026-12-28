package com.iutraderai.analysis

import kotlin.math.max

/**
 * Ciclo silencioso de validação. Os preços são coordenadas normalizadas
 * extraídas dos candles visíveis, não cotações reais da corretora.
 */
class SignalCycleController(
    private val validationTimeoutMs: Long = 30_000L,
    private val publicSignalDurationMs: Long = 3_000L
) {
    enum class EventType {
        CANDIDATE_STARTED, CANDIDATE_MISSED, CANDIDATE_TIMED_OUT,
        BOT_APPROVED, SIGNAL_PUBLISHED, SIGNAL_EXPIRED, VALIDATED_WITHOUT_SIGNAL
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
    private var pendingDirection: NextMove? = null
    private var pendingSince = 0L
    private var pendingFrames = 0
    private var retryAfter = 0L
    private var publicUntil = 0L
    private var approvedAt = 0L
    private val userForecastWaitMs = 4_000L
    private val approvedDisplayMs = 1_000L
    private val requiredStableFrames = 5
    private val requiredStableMs = 1_500L
    private val retryCooldownMs = 5_000L

    @Synchronized
    fun update(
        internalPrediction: NextMovePrediction,
        currentPrediction: NextMovePrediction,
        candles: List<Candle>,
        now: Long,
        livePrice: Double? = null
    ): Event? {
        if (publicUntil > 0L) {
            if (now < publicUntil) return null
            publicUntil = 0L
            return Event(EventType.SIGNAL_EXPIRED)
        }
        if (approvedAt > 0L) {
            val elapsed = now - approvedAt
            if (elapsed < approvedDisplayMs) return null
            if (currentPrediction.direction != NextMove.AGUARDAR) {
                approvedAt = 0L
                publicUntil = now + publicSignalDurationMs
                return Event(EventType.SIGNAL_PUBLISHED, currentPrediction.direction, prediction = currentPrediction)
            }
            if (elapsed >= userForecastWaitMs) {
                approvedAt = 0L
                return Event(EventType.VALIDATED_WITHOUT_SIGNAL)
            }
            return null
        }
        if (candles.size < 9) return null

        val price = livePrice ?: candles.last().close
        if (!price.isFinite()) return null
        val active = candidate
        if (active == null) {
            if (now < retryAfter) return null
            val direction = internalPrediction.direction
            if (direction == NextMove.AGUARDAR) {
                pendingDirection = null
                pendingSince = 0L
                pendingFrames = 0
                return null
            }
            if (pendingDirection != direction) {
                pendingDirection = direction
                pendingSince = now
                pendingFrames = 1
                return null
            }
            pendingFrames++
            if (pendingFrames < requiredStableFrames || now - pendingSince < requiredStableMs) return null
            val avgRange = candles.takeLast(12)
                .map { (it.high - it.low).coerceAtLeast(0.0001) }
                .average().coerceAtLeast(0.0001)
            val threshold = max(avgRange * 0.08, 0.0008)
            candidate = Candidate(direction, price, threshold, now)
            pendingDirection = null
            pendingSince = 0L
            pendingFrames = 0
            return Event(EventType.CANDIDATE_STARTED, direction, price, price, threshold)
        }

        if (now - active.startedAt >= validationTimeoutMs) {
            candidate = null
            retryAfter = now + retryCooldownMs
            return Event(EventType.CANDIDATE_TIMED_OUT, active.direction, active.anchor, price, active.threshold)
        }

        val favorable = when (active.direction) {
            NextMove.SUBIR -> price >= active.anchor + active.threshold
            NextMove.DESCER -> price <= active.anchor - active.threshold
            NextMove.AGUARDAR -> false
        }
        val invalidated = when (active.direction) {
            NextMove.SUBIR -> price <= active.anchor - active.threshold * 1.25
            NextMove.DESCER -> price >= active.anchor + active.threshold * 1.25
            NextMove.AGUARDAR -> true
        }
        if (invalidated) {
            candidate = null
            retryAfter = now + retryCooldownMs
            return Event(EventType.CANDIDATE_MISSED, active.direction, active.anchor, price, active.threshold)
        }
        if (!favorable) return null

        candidate = null
        // A hipótese interna foi validada pelo movimento observado.
        // Agora começa uma nova leitura independente para o usuário.
        approvedAt = now
        return Event(EventType.BOT_APPROVED, active.direction, active.anchor, price, active.threshold)
    }

    /** Compatibilidade para chamadas antigas e testes. */
    @Synchronized
    fun update(prediction: NextMovePrediction, candles: List<Candle>, now: Long): Event? =
        update(prediction, prediction, candles, now)

    /** Texto curto da etapa real do ciclo, para a janela flutuante. */
    @Synchronized
    fun progressMessage(internalPrediction: NextMovePrediction, now: Long): String? {
        val active = candidate
        if (approvedAt > 0L) return "PREVISÃO DO BOT APROVADA\nGerando uma nova previsão para você."
        if (active != null) {
            val label = if (active.direction == NextMove.SUBIR) "COMPRA / SUBIDA" else "VENDA / DESCIDA"
            val remaining = ((validationTimeoutMs - (now - active.startedAt) + 999L) / 1_000L).coerceAtLeast(0L)
            return "BOT MARCOU $label\nPreço marcado no gráfico · " + remaining + "s"
        }
        if (now < retryAfter) return "ANALISANDO NOVAMENTE\nAguardando estabilizar a próxima previsão."
        if (pendingDirection != null) return "ANALISANDO A PREVISÃO\nConfirmando a direção antes de marcar."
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
        pendingDirection = null
        pendingSince = 0L
        pendingFrames = 0
        retryAfter = 0L
        publicUntil = 0L
        approvedAt = 0L
    }
}
