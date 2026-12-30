package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.max

enum class NextMove { SUBIR, DESCER, AGUARDAR }

data class NextMovePrediction(
    val direction: NextMove,
    /** Índice de qualidade dos sinais observados; não representa chance estatística. */
    val quality: Int,
    val reasons: List<String>,
    val detail: String
)

/**
 * Estimativa direcional baseada nos candles visíveis.
 * O candle em formação nunca decide sozinho; RSI extremo não é gatilho
 * de reversão; movimentos contra a tendência exigem confirmação estrutural.
 */
object NextMovePredictor {
    private const val MIN_CLOSED_CANDLES = 8

    /** Análise mais sensível usada apenas para criar a hipótese silenciosa. */
    fun evaluateForCandidate(
        candles: List<Candle>,
        reading: Reading? = null,
        tenReadings: TenReadingSignals? = null,
        learningAdjustment: Double = 0.0
    ): NextMovePrediction = evaluateInternal(candles, reading, tenReadings,
        learningAdjustment, candidateMode = true)

    /** Análise mais exigente usada novamente antes de liberar o sinal público. */
    fun evaluate(
        candles: List<Candle>,
        reading: Reading? = null,
        tenReadings: TenReadingSignals? = null,
        learningAdjustment: Double = 0.0
    ): NextMovePrediction = evaluateInternal(candles, reading, tenReadings,
        learningAdjustment, candidateMode = false)

    private fun evaluateInternal(
        candles: List<Candle>,
        reading: Reading?,
        tenReadings: TenReadingSignals?,
        learningAdjustment: Double,
        candidateMode: Boolean
    ): NextMovePrediction {
        val deduped = CandleDedup.dedupe(candles).first
        val (closed, forming) = ClosedCandles.split(deduped)
        val valid = closed.filter { c ->
            c.high >= c.low && c.open.isFinite() && c.close.isFinite() &&
                c.high.isFinite() && c.low.isFinite() && c.high - c.low > 0.000001
        }
        if (valid.size < MIN_CLOSED_CANDLES) return waiting(
            "Aguardando pelo menos $MIN_CLOSED_CANDLES candles fechados válidos; encontrados ${valid.size}."
        )

        val recent = valid.takeLast(24)
        val avgRange = recent.map { (it.high - it.low).coerceAtLeast(0.0001) }
            .average().coerceAtLeast(0.0001)
        val closes = recent.map { it.close }
        val short = normalizedMove(closes, 4, avgRange)
        val medium = normalizedMove(closes, 8, avgRange)
        val long = normalizedMove(closes, minOf(16, closes.size - 1), avgRange)
        val bodyPressure = bodyPressure(recent.takeLast(8))
        val structure = structureDirection(recent)
        val acceleration = (short - normalizedMove(closes.dropLast(4), 4, avgRange))
            .coerceIn(-1.0, 1.0)
        val breakout = breakoutDirection(recent, avgRange)
        val formingPressure = forming?.let { formingSignal(it) } ?: 0.0

        val indicators = reading?.indicators
        var indicator = 0.0
        if (indicators != null) {
            val fast = indicators.emaFast
            val slow = indicators.emaSlow
            if (fast != null && slow != null)
                indicator += ((fast - slow) / (avgRange * 2.5)).coerceIn(-1.0, 1.0) * 0.45
            // RSI extremo mede força; não significa reversão automática.
            indicators.rsi?.let { rsi ->
                indicator += ((rsi - 50.0) / 35.0).coerceIn(-1.0, 1.0) * 0.20
            }
            indicators.macdHistogram?.let { hist ->
                indicator += (hist / (avgRange * 1.5)).coerceIn(-1.0, 1.0) * 0.35
            }
        }
        indicator = indicator.coerceIn(-1.0, 1.0)
        val expert = reading?.score?.coerceIn(-1.0, 1.0) ?: 0.0
        val trend = reading?.trend ?: inferTrend(short, medium, long, structure)

        // O preditor principal já usa candles, indicadores e leitura Expert.
        // As dez leituras vêm dos mesmos candles: não somamos sua pontuação
        // novamente para evitar dupla contagem. Elas funcionam como veto de
        // conflito/confirmacão antes de qualquer hipótese ser liberada.
        // A direção dos candles entra como uma única leitura composta.
        // Indicadores/Expert continuam participando, mas sem recontar as
        // dez leituras que derivam da mesma série de candles.
        val central = CandleCentralAnalyzer.analyze(valid)
        // Memória histórica tem influência pequena e limitada; nunca supera
        // os vetos de conflito, candle em formação ou reversão estrutural.
        var score = (central.score * 0.78 + indicator * 0.14 +
            expert * 0.08 + learningAdjustment.coerceIn(-0.12, 0.12)).coerceIn(-1.0, 1.0)

        val strongUp = trend == Trend.ALTA && medium > 0.08 && long > 0.10 && structure > -0.10
        val strongDown = trend == Trend.BAIXA && medium < -0.08 && long < -0.10 && structure < 0.10
        // Contra-tendência só é aceita quando há quebra + perda de força
        // em vários horizontes, não por um pavio ou candle isolado.
        val confirmedBearBreak = short < -0.28 && medium < -0.12 &&
            acceleration < -0.12 && breakout < -0.20 && structure < -0.12
        val confirmedBullBreak = short > 0.28 && medium > 0.12 &&
            acceleration > 0.12 && breakout > 0.20 && structure > 0.12
        if (strongUp && !confirmedBearBreak) score = max(score, 0.18)
        if (strongDown && !confirmedBullBreak) score = minOf(score, -0.18)

        val factors = listOf(central.momentum, central.anatomy,
            central.structure, central.acceleration)
        val upVotes = factors.count { it > 0.12 }
        val downVotes = factors.count { it < -0.12 }
        val tenScore = tenReadings?.score ?: 0.0
        val tenParts = tenReadings?.let { listOf(
            it.recent, it.forming, it.structure, it.body, it.wick,
            it.level, it.streak, it.rsiDivergence, it.rangePosition, it.acceleration
        ) }.orEmpty()
        val tenUp = tenParts.count { it > 0.08 }
        val tenDown = tenParts.count { it < -0.08 }
        // Sem leituras suficientes, com direção fraca ou com oposição relevante,
        // o bot permanece em AGUARDAR. A regra vale também para a hipótese interna.
        // Compatibilidade dos testes/chamadas antigas sem dez leituras.
        // No fluxo de captura, com 9+ candles detectados, TenReadingsDisplay
        // fornece o conjunto e o veto rigoroso é aplicado normalmente.
        val tenConfirmsUp = tenReadings == null || (tenScore >= 0.04 &&
            tenUp >= 2 && tenDown <= 3)
        val tenConfirmsDown = tenReadings == null || (tenScore <= -0.04 &&
            tenDown >= 2 && tenUp <= 3)
        // A vela em formação é observada a cada quadro capturado. Ela nunca
        // cria uma entrada sozinha; quando mostra corpo forte contra a direção
        // candidata, bloqueia temporariamente a entrada até os sinais voltarem
        // a concordar. Isso evita reagir a uma virada intravela ainda instável.
        val formingOpposesUp = forming?.let {
            it.direction == CandleDirection.BAIXA && it.bodyFraction >= 0.60
        } ?: false
        val formingOpposesDown = forming?.let {
            it.direction == CandleDirection.ALTA && it.bodyFraction >= 0.60
        } ?: false
        // Padrões usam somente candles fechados. Reversões estruturais fortes
        // funcionam como veto; não somam pontos nem geram entrada isoladamente.
        val pattern = PricePatternDetector.analyze(deduped)
        val patternOpposesUp = pattern.direction < 0 && pattern.strength >= 0.55 &&
            pattern.pattern in setOf(PricePattern.REJEICAO_TOPO, PricePattern.REVERSAO_V)
        val patternOpposesDown = pattern.direction > 0 && pattern.strength >= 0.55 &&
            pattern.pattern in setOf(PricePattern.REJEICAO_FUNDO, PricePattern.REVERSAO_V)
        val reasons = mutableListOf<String>()
        reasons += "Leitura central dos candles: ${central.direction.name}, força ${central.strength}/100, confiança estrutural ${fmt(central.confidence)}; grupos impulso ${fmt(central.momentum)}, anatomia ${fmt(central.anatomy)}, estrutura ${fmt(central.structure)}, aceleração ${fmt(central.acceleration)}"
        reasons += "Dez leituras: ${tenUp} para alta, ${tenDown} para baixa; confirmação ${if (tenConfirmsUp) "SUBIR" else if (tenConfirmsDown) "DESCER" else "insuficiente/conflitante"}"
        reasons += "Horizontes: curto ${fmt(short)}, médio ${fmt(medium)}, longo ${fmt(long)}"
        reasons += "Pressão dos candles: ${fmt(bodyPressure)}; estrutura: ${fmt(structure)}"
        reasons += "Aceleração: ${fmt(acceleration)}; rompimento: ${fmt(breakout)}"
        if (forming != null) {
            reasons += "Candle em formação observado ao vivo: direção ${forming.direction.name}, corpo " +
                fmt(forming.bodyFraction) + "; é monitorado separadamente e não substitui os candles fechados"
            reasons += "Pressão intravela observada: ${fmt(formingPressure)} (confirmação/veto, não tendência histórica)"
        }
        indicators?.rsi?.let { reasons += "RSI ${ "%.0f".format(it) } (não usado como gatilho isolado)" }
        reasons += "Tendência de contexto: ${trend.name}"
        reasons += "Padrão: ${pattern.description}"

        // Tendência de contexto não é veto absoluto: ela só bloqueia
        // uma reversão quando curto, médio e estrutura ainda apontam juntos
        // com força para a tendência contrária.
        val conflictsWithUp = trend == Trend.BAIXA && short < -0.30 &&
            medium < -0.16 && structure < -0.12 && !confirmedBullBreak
        val conflictsWithDown = trend == Trend.ALTA && short > 0.30 &&
            medium > 0.16 && structure > 0.12 && !confirmedBearBreak
        // A direção não depende exclusivamente dos votos do analisador central:
        // em séries curtas e limpas os quatro grupos podem ficar abaixo do corte
        // apesar de curto/médio/longo concordarem. Nesses casos a tendência
        // confirmada dos horizontes serve como confirmação alternativa.
        val alignedUp = trend == Trend.ALTA && short > 0.08 && medium > 0.08 &&
            long > 0.04 && structure > -0.20
        val alignedDown = trend == Trend.BAIXA && short < -0.08 && medium < -0.08 &&
            long < -0.04 && structure < 0.20
        val direction = when {
            score >= (if (candidateMode) 0.10 else 0.15) &&
                (upVotes >= 1 || strongUp || alignedUp) && !conflictsWithUp &&
                tenConfirmsUp && !formingOpposesUp && !patternOpposesUp -> NextMove.SUBIR
            score <= -(if (candidateMode) 0.10 else 0.15) &&
                (downVotes >= 1 || strongDown || alignedDown) && !conflictsWithDown &&
                tenConfirmsDown && !formingOpposesDown && !patternOpposesDown -> NextMove.DESCER
            else -> NextMove.AGUARDAR
        }
        val agreement = max(upVotes, downVotes) / 4.0
        val quality = when (direction) {
            NextMove.AGUARDAR -> (35 + abs(score) * 22 + agreement * 8).toInt().coerceIn(35, 58)
            else -> (52 + abs(score) * 22 + agreement * 10).toInt().coerceIn(52, 84)
        }
        val detail = when (direction) {
            NextMove.SUBIR -> "Os horizontes e a pressão compradora estão alinhados. É uma estimativa, não garantia de alta."
            NextMove.DESCER -> "Os horizontes e a pressão vendedora estão alinhados, com confirmação além de um candle isolado. É uma estimativa, não garantia de queda."
            NextMove.AGUARDAR -> "Os sinais ainda não confirmam uma direção com concordância suficiente. Melhor aguardar."
        }
        return NextMovePrediction(direction, quality, reasons.take(9), detail)
    }

    private fun normalizedMove(values: List<Double>, bars: Int, avgRange: Double): Double {
        if (values.size < 2) return 0.0
        val n = minOf(bars, values.size - 1)
        return ((values.last() - values[values.size - 1 - n]) /
            (avgRange * n * 0.85)).coerceIn(-1.0, 1.0)
    }

    private fun bodyPressure(candles: List<Candle>): Double {
        if (candles.isEmpty()) return 0.0
        var weighted = 0.0
        var totalWeight = 0.0
        candles.forEachIndexed { index, c ->
            val range = (c.high - c.low).coerceAtLeast(0.0001)
            val body = ((c.close - c.open) / range).coerceIn(-1.0, 1.0)
            val weight = 0.65 + 0.35 * (index + 1) / candles.size
            weighted += body * weight
            totalWeight += weight
        }
        return if (totalWeight == 0.0) 0.0 else (weighted / totalWeight).coerceIn(-1.0, 1.0)
    }

    private fun structureDirection(candles: List<Candle>): Double {
        if (candles.size < 6) return 0.0
        val half = candles.size / 2
        val first = candles.take(half)
        val last = candles.takeLast(half)
        val highShift = last.maxOf { it.high } - first.maxOf { it.high }
        val lowShift = last.minOf { it.low } - first.minOf { it.low }
        val scale = candles.map { it.high - it.low }.average().coerceAtLeast(0.0001) * 5.0
        return ((highShift + lowShift) / (2.0 * scale)).coerceIn(-1.0, 1.0)
    }

    private fun breakoutDirection(candles: List<Candle>, avgRange: Double): Double {
        if (candles.size < 7) return 0.0
        val last = candles.last()
        val prior = candles.dropLast(1).takeLast(6)
        val body = abs(last.close - last.open)
        val conviction = (body / (avgRange * 0.75)).coerceIn(0.0, 1.0)
        return when {
            last.close > prior.maxOf { it.high } && last.close > last.open -> conviction
            last.close < prior.minOf { it.low } && last.close < last.open -> -conviction
            else -> 0.0
        }
    }

    private fun formingSignal(candle: FormingInfo): Double {
        val direction = when (candle.direction) {
            CandleDirection.ALTA -> 1.0
            CandleDirection.BAIXA -> -1.0
            CandleDirection.NEUTRO -> 0.0
        }
        return (direction * candle.bodyFraction.coerceIn(0.0, 1.0)).coerceIn(-1.0, 1.0)
    }

    private fun inferTrend(short: Double, medium: Double, long: Double, structure: Double): Trend =
        when {
            short > 0.12 && medium > 0.08 && (long > 0.04 || structure > 0.12) -> Trend.ALTA
            short < -0.12 && medium < -0.08 && (long < -0.04 || structure < -0.12) -> Trend.BAIXA
            else -> Trend.LATERAL
        }

    private fun waiting(message: String) = NextMovePrediction(
        NextMove.AGUARDAR, 0, listOf(message),
        "Dados insuficientes ou inválidos para estimar o próximo movimento."
    )

    private fun fmt(value: Double) = "%.2f".format(value)
}
