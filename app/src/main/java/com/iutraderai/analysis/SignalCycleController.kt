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
        val startedAt: Long,
        val anchorRange: Double,
        val quality: Int,
        var bestPrice: Double
    )

    private var candidate: Candidate? = null
    private var pendingDirection: NextMove? = null
    private var pendingSince = 0L
    private var pendingFrames = 0
    private var retryAfter = 0L
    private var publicUntil = 0L
    private var approvedAt = 0L
    // Direção que passou pela validação. A publicação nunca pode substituí-la
    // por uma nova leitura de direção oposta durante a tela de aprovação.
    private var approvedDirection: NextMove? = null
    // A velocidade depende da qualidade calculada pelo preditor: sinais fortes
    // precisam de menos amostras; sinais medianos/fracos continuam mais cautelosos.
    private val userForecastWaitMs = 1_500L
    private val approvedDisplayMs = 250L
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
            val validatedDirection = approvedDirection
            if (validatedDirection == null) {
                approvedAt = 0L
                return Event(EventType.VALIDATED_WITHOUT_SIGNAL)
            }
            // Só publica se a segunda leitura confirmar EXATAMENTE a direção
            // aprovada. Uma leitura oposta cancela a publicação; não pode
            // transformar uma COMPRA aprovada em VENDA (ou vice-versa).
            if (currentPrediction.direction == validatedDirection) {
                approvedAt = 0L
                approvedDirection = null
                publicUntil = now + publicSignalDurationMs
                val lockedPrediction = currentPrediction.copy(direction = validatedDirection)
                return Event(EventType.SIGNAL_PUBLISHED, validatedDirection, prediction = lockedPrediction)
            }
            if (currentPrediction.direction != NextMove.AGUARDAR) {
                approvedAt = 0L
                approvedDirection = null
                retryAfter = now + retryCooldownMs
                return Event(EventType.VALIDATED_WITHOUT_SIGNAL)
            }
            if (elapsed >= userForecastWaitMs) {
                approvedAt = 0L
                approvedDirection = null
                return Event(EventType.VALIDATED_WITHOUT_SIGNAL)
            }
            return null
        }
        if (candles.size < 9) return null

        val price = livePrice ?: candles.last().close
        if (!price.isFinite()) return null
        val currentRange = candles.takeLast(12)
            .map { (it.high - it.low).coerceAtLeast(0.0001) }
            .average().coerceAtLeast(0.0001)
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
            val quality = internalPrediction.quality.coerceIn(0, 100)
            val requiredFrames = when {
                quality >= 70 -> 3
                quality >= 60 -> 4
                else -> 5
            }
            val requiredMs = when {
                quality >= 70 -> 600L
                quality >= 60 -> 900L
                else -> 1_500L
            }
            if (pendingDirection != direction) {
                pendingDirection = direction
                pendingSince = now
                pendingFrames = 1
                return null
            }
            pendingFrames++
            if (pendingFrames < requiredFrames || now - pendingSince < requiredMs) return null
            val threshold = max(currentRange * 0.08, 0.0008)
            candidate = Candidate(direction, price, threshold, now, currentRange, quality, price)
            pendingDirection = null
            pendingSince = 0L
            pendingFrames = 0
            return Event(EventType.CANDIDATE_STARTED, direction, price, price, threshold)
        }

        // A escala vertical do gráfico pode mudar automaticamente. Ajustamos
        // a distância da âncora pela faixa média atual dos candles, para que
        // zoom/reescala não deixe a linha presa à coordenada antiga da tela.
        val scaleRatio = (currentRange / active.anchorRange).coerceIn(0.20, 5.0)
        val mappedAnchor = price - (price - active.anchor) * scaleRatio
        val directionalMove = when (active.direction) {
            NextMove.SUBIR -> price - mappedAnchor
            NextMove.DESCER -> mappedAnchor - price
            NextMove.AGUARDAR -> Double.NEGATIVE_INFINITY
        }
        if (active.direction == NextMove.SUBIR && price > active.bestPrice) active.bestPrice = price
        if (active.direction == NextMove.DESCER && price < active.bestPrice) active.bestPrice = price

        val qualityTimeoutMs = when {
            active.quality >= 70 -> 12_000L
            active.quality >= 60 -> 20_000L
            else -> validationTimeoutMs
        }
        val effectiveTimeoutMs = minOf(validationTimeoutMs, qualityTimeoutMs)
        if (now - active.startedAt >= effectiveTimeoutMs) {
            candidate = null
            retryAfter = now + retryCooldownMs
            // No encerramento, considera também o deslocamento líquido
            // favorável menor: não declarar falha só porque não atingiu o
            // alvo mais exigente durante a janela de 30 segundos.
            if (directionalMove >= active.threshold * 0.20) {
                approvedAt = now
                approvedDirection = active.direction
                return Event(EventType.BOT_APPROVED, active.direction, active.anchor, price, active.threshold)
            }
            return Event(EventType.CANDIDATE_TIMED_OUT, active.direction, active.anchor, price, active.threshold)
        }

        val thresholdNow = max(currentRange * 0.08, 0.0008)
        val favorable = directionalMove >= thresholdNow
        val invalidated = when (active.direction) {
            NextMove.SUBIR -> price <= mappedAnchor - thresholdNow * 1.25
            NextMove.DESCER -> price >= mappedAnchor + thresholdNow * 1.25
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
        approvedDirection = active.direction
        return Event(EventType.BOT_APPROVED, active.direction, active.anchor, price, active.threshold)
    }

    /** Coordenada normalizada atual da âncora, recalculada após zoom/escala. */
    @Synchronized
    fun markerAnchor(livePrice: Double, candles: List<Candle>): Double? {
        val active = candidate ?: return null
        if (!livePrice.isFinite() || candles.isEmpty()) return null
        val currentRange = candles.takeLast(12)
            .map { (it.high - it.low).coerceAtLeast(0.0001) }
            .average().coerceAtLeast(0.0001)
        val ratio = (currentRange / active.anchorRange).coerceIn(0.20, 5.0)
        return (livePrice - (livePrice - active.anchor) * ratio).coerceIn(0.0, 1.0)
    }

    /** Compatibilidade para chamadas antigas e testes. */
    @Synchronized
    fun update(prediction: NextMovePrediction, candles: List<Candle>, now: Long): Event? =
        update(prediction, prediction, candles, now)

    /** Texto curto da etapa real do ciclo, para a janela flutuante. */
    @Synchronized
    fun progressMessage(
        internalPrediction: NextMovePrediction,
        now: Long,
        livePrediction: NextMovePrediction = internalPrediction
    ): String? {
        val active = candidate
        fun directionLabel(direction: NextMove) = when (direction) {
            NextMove.SUBIR -> "ALTA / SUBIR"
            NextMove.DESCER -> "BAIXA / DESCER"
            NextMove.AGUARDAR -> "NEUTRO / AGUARDAR"
        }
        if (approvedAt > 0L) return "PREVISÃO DO BOT APROVADA\nGerando uma nova previsão para você."
        if (active != null) {
            val label = if (active.direction == NextMove.SUBIR) "COMPRA / SUBIDA" else "VENDA / DESCIDA"
            val remaining = ((minOf(validationTimeoutMs, when { active.quality >= 70 -> 12_000L; active.quality >= 60 -> 20_000L; else -> validationTimeoutMs }) - (now - active.startedAt) + 999L) / 1_000L).coerceAtLeast(0L)
            return "BOT MARCOU $label\nLeitura atual: ${directionLabel(livePrediction.direction)} · ${remaining}s"
        }
        if (now < retryAfter) return "ANALISANDO NOVAMENTE\nLeitura atual: ${directionLabel(livePrediction.direction)}."
        if (pendingDirection != null) return "ANALISANDO A PREVISÃO\nConfirmando: ${directionLabel(pendingDirection!!)}."
        if (publicUntil > 0L) return null
        return when (livePrediction.direction) {
            NextMove.SUBIR -> "ANÁLISE AO VIVO: ALTA / SUBIR\nSinais compradores em avaliação; aguardando confirmação."
            NextMove.DESCER -> "ANÁLISE AO VIVO: BAIXA / DESCER\nSinais vendedores em avaliação; aguardando confirmação."
            NextMove.AGUARDAR -> "ANÁLISE AO VIVO: NEUTRO\nComparando sinais de alta e baixa; aguardando direção clara."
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
        approvedDirection = null
    }
}
