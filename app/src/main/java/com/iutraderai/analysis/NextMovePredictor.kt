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
 * Estima o próximo candle usando a tendência geral recebida do analisador
 * e a estrutura dos candles visíveis. A linha de preço ao vivo é visual e
 * não é entrada do preditor. Reversões exigem confirmação estrutural.
 */
object NextMovePredictor {
    private const val MIN_CLOSED_CANDLES = 8

    /** Análise mais sensível usada apenas para criar a hipótese silenciosa. */
    fun evaluateForCandidate(
        candles: List<Candle>, reading: Reading? = null,
        detailed: DetailedTrendSignals? = null,
        tenReadings: TenReadingSignals? = null
    ): NextMovePrediction = evaluateInternal(candles, reading, detailed, tenReadings, candidateMode = true)

    /** Análise mais exigente usada novamente antes de liberar o sinal público. */
    fun evaluate(
        candles: List<Candle>, reading: Reading? = null,
        detailed: DetailedTrendSignals? = null,
        tenReadings: TenReadingSignals? = null
    ): NextMovePrediction = evaluateInternal(candles, reading, detailed, tenReadings, candidateMode = false)

    private fun evaluateInternal(
        candles: List<Candle>,
        reading: Reading?,
        detailed: DetailedTrendSignals?,
        tenReadings: TenReadingSignals?,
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
        // Inclui SMA, linha MACD, rompimento, Fibonacci e consolidação.
        if (indicators != null) {
            val sf = indicators.smaFast; val ss = indicators.smaSlow
            if (sf != null && ss != null)
                indicator += ((sf - ss) / (avgRange * 2.5)).coerceIn(-1.0, 1.0) * 0.18
            indicators.macd?.let { m -> indicators.macdSignal?.let { sig ->
                indicator += ((m - sig) / (avgRange * 1.5)).coerceIn(-1.0, 1.0) * 0.10
            } }
            indicators.breakout?.let { b ->
                if (b.contains("para cima")) indicator += 0.22
                if (b.contains("para baixo")) indicator -= 0.22
            }
            if (indicators.fibLevels.isNotEmpty()) {
                val last = valid.last()
                val nearest = indicators.fibLevels.minByOrNull { abs(it - last.close) }
                if (nearest != null && abs(nearest - last.close) <= avgRange * 0.18) {
                    val upper = last.high - maxOf(last.open, last.close)
                    val lower = minOf(last.open, last.close) - last.low
                    if (lower > upper * 1.35) indicator += 0.08
                    if (upper > lower * 1.35) indicator -= 0.08
                }
            }
            if (indicators.consolidation) indicator *= 0.72
            val confluenceText = indicators.confluence.joinToString(" ").lowercase()
            if (confluenceText.contains("acima") || confluenceText.contains("positivo")) indicator += 0.06
            if (confluenceText.contains("abaixo") || confluenceText.contains("negativo")) indicator -= 0.06
        }
        indicator = indicator.coerceIn(-1.0, 1.0)
        val expert = reading?.score?.coerceIn(-1.0, 1.0) ?: 0.0
        val expertFactorInput = reading?.let { r ->
            var numerator = 0.0
            var denominator = 0.0
            for ((name, value) in r.expertFactors) {
                val weight = r.expertWeights[name] ?: continue
                numerator += value.coerceIn(-1.0, 1.0) * weight
                denominator += weight
            }
            if (denominator > 0.0) (numerator / denominator).coerceIn(-1.0, 1.0) else expert
        } ?: 0.0
        // O BOT recebe a tendência geral exibida pelo analisador.
        // O movimento instantâneo da linha de preço não participa da previsão.
        // A decisão é sobre o PRÓXIMO candle, combinando a tendência recebida
        // com a estrutura e o histórico recente dos candles detectados.
        val trend = reading?.trend ?: inferTrend(short, medium, long, structure)
        val trendInput = when (trend) {
            Trend.ALTA -> 0.75
            Trend.BAIXA -> -0.75
            else -> 0.0
        }
        // Recebe a seção "Detalhe" que já aparece na tela: candles fechados
        // ponderados, candle em formação e direção de topos/fundos.
        val detailInput = detailed?.score?.coerceIn(-1.0, 1.0) ?: 0.0
        val tenReadingsInput = tenReadings?.score?.coerceIn(-1.0, 1.0) ?: 0.0
        // Dados adicionais exibidos na janela: níveis, extras, confluência,
        // força, regime e confiança agora entram no cálculo e na votação.
        val levelTouches = reading?.levelTouches
        var levelTouchInput = 0.0
        if (levelTouches != null) {
            if (levelTouches.nearSupport) levelTouchInput += 0.18
            if (levelTouches.nearResistance) levelTouchInput -= 0.18
            levelTouchInput += (levelTouches.supportRejections * 0.07).coerceAtMost(0.21)
            levelTouchInput -= (levelTouches.resistanceRejections * 0.07).coerceAtMost(0.21)
            if (levelTouches.supportWeakening) levelTouchInput -= 0.08
            if (levelTouches.resistanceWeakening) levelTouchInput += 0.08
        }
        levelTouchInput = levelTouchInput.coerceIn(-1.0, 1.0)
        val extras = reading?.extras
        var extrasInput = 0.0
        if (extras != null) {
            extrasInput += when {
                extras.rsiDivergence?.contains("topo", ignoreCase = true) == true -> -0.28
                extras.rsiDivergence?.contains("fundo", ignoreCase = true) == true -> 0.28
                else -> 0.0
            }
            extrasInput += when (extras.streakDirection) {
                CandleDirection.ALTA -> (extras.streak / 7.0).coerceAtMost(0.12)
                CandleDirection.BAIXA -> -(extras.streak / 7.0).coerceAtMost(0.12)
                else -> 0.0
            }
            if (extras.bodiesGrowing == true) extrasInput += bodyPressure * 0.10
            if (extras.bodiesGrowing == false) extrasInput -= bodyPressure * 0.06
            if (extras.wickRejections >= 2) extrasInput += tenReadings?.wick ?: 0.0
            extras.rangePositionPct?.let { pct ->
                if (pct >= 90) extrasInput -= 0.08
                if (pct <= 10) extrasInput += 0.08
            }
        }
        extrasInput = extrasInput.coerceIn(-1.0, 1.0)
        val confluenceVotes = reading?.confluenceVotes
        val confluenceInput = confluenceVotes?.let { votes ->
            val total = votes.total.coerceAtLeast(1)
            ((votes.alta - votes.baixa).toDouble() / total).coerceIn(-1.0, 1.0)
        } ?: 0.0
        val strengthInput = when (reading?.strength) {
            TrendStrength.FORTE -> expert
            TrendStrength.MODERADA -> expert * 0.65
            TrendStrength.FRACA -> expert * 0.30
            else -> 0.0
        }
        val confidenceInput = if (reading != null) expert * reading.confidence.coerceIn(0.0, 1.0) else 0.0
        val regimeInput = when (reading?.regime) {
            MarketRegime.TENDENCIA_FORTE -> expert * 0.20
            MarketRegime.TENDENCIA -> expert * 0.12
            MarketRegime.CALMO -> expert * 0.04
            MarketRegime.VOLATIL -> expert * 0.02
            MarketRegime.LATERAL, null -> 0.0
        }
        // Cérebro organizado em quatro grupos independentes.
        // Cada grupo consolida sinais correlacionados antes de entrar na decisão,
        // evitando que RSI/EMA/MACD ou leituras derivadas dos mesmos candles
        // sejam contados como várias confirmações independentes.
        fun groupAverage(values: List<Double>): Double =
            if (values.isEmpty()) 0.0 else values.map { it.coerceIn(-1.0, 1.0) }.average().coerceIn(-1.0, 1.0)

        // Tendência: combina os horizontes observados com a tendência geral
        // e o resultado do Expert. A média limita a influência de sinais correlacionados.
        val trendGroup = groupAverage(listOf(
            short, medium, long, trendInput, expert, expertFactorInput
        ))
        // Estrutura: incorpora o resumo completo de Detalhe e das Dez Leituras,
        // sem deixar de considerar topos/fundos e reações aos níveis.
        val structureGroup = groupAverage(listOf(
            structure, detailInput, tenReadingsInput, levelTouchInput
        ))
        // Momentum: inclui explicitamente a formação atual e as leituras
        // numéricas de momentum; a linha de preço instantânea continua fora do cérebro.
        val momentumGroup = groupAverage(listOf(
            bodyPressure, acceleration, formingPressure,
            detailed?.formingScore ?: 0.0,
            indicator, tenReadings?.recent ?: 0.0,
            tenReadings?.forming ?: 0.0, tenReadings?.body ?: 0.0,
            tenReadings?.acceleration ?: 0.0
        ))
        // Confirmação: agrega rompimento, confluência, rejeições/divergências
        // e qualidade do regime. Fatores derivados do Expert viram um só voto.
        val expertQualityConfirmation = groupAverage(listOf(
            strengthInput, confidenceInput, regimeInput
        ))
        val confirmationGroup = groupAverage(listOf(
            breakout, confluenceInput, extrasInput,
            tenReadings?.wick ?: 0.0,
            tenReadings?.rsiDivergence ?: 0.0,
            tenReadings?.streak ?: 0.0,
            tenReadings?.rangePosition ?: 0.0,
            expertQualityConfirmation
        ))

        // Os quatro grupos têm peso fixo e somam 1.0. A direção geral recebida
        // participa como contexto, mas não bloqueia uma reversão confirmada.
        val score = (
            trendGroup * 0.30 +
            structureGroup * 0.25 +
            momentumGroup * 0.25 +
            confirmationGroup * 0.20
        )
        val boundedScore = score.coerceIn(-1.0, 1.0)
        val factors = listOf(trendGroup, structureGroup, momentumGroup, confirmationGroup)
        val voteCount = factors.size
        val upVotes = factors.count { it > 0.08 }
        val downVotes = factors.count { it < -0.08 }
        val reasons = mutableListOf<String>()
        reasons += "Grupos do cérebro: tendência ${fmt(trendGroup)}, estrutura ${fmt(structureGroup)}, momentum ${fmt(momentumGroup)}, confirmação ${fmt(confirmationGroup)}"
        reasons += "Horizontes: curto ${fmt(short)}, médio ${fmt(medium)}, longo ${fmt(long)}"
        reasons += "Pressão dos candles: ${fmt(bodyPressure)}; estrutura: ${fmt(structure)}"
        reasons += "Aceleração: ${fmt(acceleration)}; rompimento: ${fmt(breakout)}"
        if (forming != null) reasons += "Candle em formação tem peso reduzido e não dispara reversão"
        indicators?.rsi?.let { reasons += "RSI ${ "%.0f".format(it) } (não usado como gatilho isolado)" }
        reasons += "Tendência geral recebida: ${trend.name} (contexto, não bloqueia reversão)"
        detailed?.let {
            reasons += "Detalhe recebido: fechados ${fmt(it.closedScore)}, candle em formação ${fmt(it.formingScore)}, topos/fundos ${fmt(it.structureScore)}"
        }
        tenReadings?.let {
            reasons += "Dez leituras: recente ${fmt(it.recent)}, formação ${fmt(it.forming)}, estrutura ${fmt(it.structure)}, corpo ${fmt(it.body)}, pavio ${fmt(it.wick)}, nível ${fmt(it.level)}, sequência ${fmt(it.streak)}, RSI ${fmt(it.rsiDivergence)}, faixa ${fmt(it.rangePosition)}, aceleração ${fmt(it.acceleration)}"
        }
        levelTouches?.let { reasons += "Níveis: suporte \${it.supportTouches} toques/\${it.supportRejections} rejeições; resistência \${it.resistanceTouches}/\${it.resistanceRejections}; perto suporte=\${it.nearSupport}, resistência=\${it.nearResistance}" }
        extras?.let { reasons += "Extras: pavios=\${it.wickRejections}, corposCrescendo=\${it.bodiesGrowing}, divergênciaRSI=\${it.rsiDivergence}, faixa=\${it.rangePositionPct}, sequência=\${it.streak}/\${it.streakDirection}" }
        indicators?.let { reasons += "Indicadores: SMA \${it.smaFast}/\${it.smaSlow}; MACD \${it.macd}/\${it.macdSignal}; Fibonacci \${it.fibLevels.size}; rompimento=\${it.breakout}; consolidação=\${it.consolidation}; confluências=\${it.confluence.size}" }
        reasons += "Força=\${reading?.strength}; regime=\${reading?.regime}; confiança=\${reading?.confidence}; confluência=\${confluenceVotes?.describe()}"
        reasons += "Concordância por grupos independentes: alta $upVotes/$voteCount; baixa $downVotes/$voteCount"

        // Não exigir três grupos em todas as situações: isso travava entradas
        // quando dois grupos fortes concordavam e os outros estavam neutros.
        // Ainda exige pontuação mínima, maioria direcional e ausência de veto forte.
        val minVotes = 2
        val threshold = if (candidateMode) 0.17 else 0.23
        val strongOppositionUp = factors.any { it <= -0.62 }
        val strongOppositionDown = factors.any { it >= 0.62 }
        val direction = when {
            boundedScore >= threshold && upVotes >= minVotes &&
                upVotes > downVotes && !strongOppositionUp -> NextMove.SUBIR
            boundedScore <= -threshold && downVotes >= minVotes &&
                downVotes > upVotes && !strongOppositionDown -> NextMove.DESCER
            else -> NextMove.AGUARDAR
        }
        val agreement = max(upVotes, downVotes).toDouble() / voteCount
        val quality = when (direction) {
            NextMove.AGUARDAR -> (35 + abs(boundedScore) * 22 + agreement * 8).toInt().coerceIn(35, 58)
            else -> (52 + abs(score) * 22 + agreement * 10).toInt().coerceIn(52, 84)
        }
        val detail = when (direction) {
            NextMove.SUBIR -> "Os horizontes e a pressão compradora estão alinhados. É uma estimativa, não garantia de alta."
            NextMove.DESCER -> "Os horizontes e a pressão vendedora estão alinhados, com confirmação além de um candle isolado. É uma estimativa, não garantia de queda."
            NextMove.AGUARDAR -> "Os sinais ainda não confirmam uma direção com concordância suficiente. Melhor aguardar."
        }
        return NextMovePrediction(direction, quality, reasons.take(14), detail)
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
