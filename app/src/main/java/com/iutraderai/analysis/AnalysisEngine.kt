package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Leitura descritiva dos candles detectados. Sem sinal de entrada,
 * sem recomendação: apenas tendência e indicadores observados.
 */
object AnalysisEngine {

    const val MIN_CANDLES_FULL = 5
    /** Abaixo disto a leitura é provisória, com confiança baixa. */
    const val MIN_CANDLES_CONFIDENT = 8

    fun analyze(allCandles: List<Candle>, nowMs: Long = System.currentTimeMillis(),
                smarter: SmarterAnalyzer? = null): Reading {
        // 1.7: descarta duplicado/fantasma e separa o candle em formação;
        // a leitura principal usa só os fechados.
        val (deduped, duplicatesRemoved) = CandleDedup.dedupe(allCandles)
        val (candles, forming) = ClosedCandles.split(deduped)
        val levelTouches = LevelTouchCounter.count(candles)
        val extras = DescriptiveExtrasAnalyzer.analyze(candles)
        val detail = (listOfNotNull(forming?.describe(), levelTouches.describe()) +
            extras.notes()).joinToString("; ")
        val detailSuffix = if (detail.isEmpty()) "" else " Detalhe: $detail."
        val refineLog = listOfNotNull(forming?.logLine(), levelTouches.logLine(),
            extras.logLine(),
            "duplicadosDescartados=$duplicatesRemoved").joinToString(" ")
        if (candles.isEmpty()) {
            return Reading(nowMs, 0, Trend.INSUFICIENTE, true, null,
                "LEITURA INSUFICIENTE: 0 candle(s) detectado(s); " +
                "são necessários pelo menos 3 para tendência provisória e $MIN_CANDLES_FULL para indicadores.",
                forming = forming, levelTouches = levelTouches,
                duplicatesRemoved = duplicatesRemoved, extras = extras)
        }
        if (candles.size < 3) {
            // 1-2 candles reais visíveis (janela cobrindo o gráfico,
            // timeframe curto): leitura provisória lateral com confiança
            // baixa, em vez de AGUARDANDO/0. Nenhum candle é inventado.
            val alta = candles.count { it.direction == CandleDirection.ALTA }
            val baixa = candles.count { it.direction == CandleDirection.BAIXA }
            return Reading(nowMs, candles.size, Trend.LATERAL, true, null,
                "Tendência provisória (lateral, força fraca) com ${candles.size} candle(s) visível(is); " +
                "confiança baixa, aguardando mais candles na tela.",
                TrendStrength.FRACA, ConfluenceVotes(alta, baixa, candles.size - alta - baixa),
                0.0, if (candles.size == 1) 0.18 else 0.26,
                forming = forming, levelTouches = levelTouches,
                duplicatesRemoved = duplicatesRemoved, extras = extras)
        }
        val closes = candles.map { it.close }
        // Motor expert por dentro (ponderação por regime, estrutura,
        // momento, filtro de ruído); a pontuação da 1.3 continua
        // participando, nada foi removido.
        val expert = Expert.assess(candles)
        // Nivel acima do expert: duas escalas (janela inteira x recentes),
        // memoria temporal dos fatores e confianca calibrada pelo
        // historico, quando o servico passa o analisador da sessao.
        val recent = TwoScale.recentOf(candles)
        val smart = smarter?.combine(expert, recent)
            ?: TwoScale.combineStateless(expert, recent)
        val rawScore = (0.75 * smart.score + 0.25 * Descriptive.score(candles)).coerceIn(-1.0, 1.0)
        val score = guardAgainstVisibleMove(candles, rawScore)
        val trend = trendOf(candles, score, expert)
        // 3-7 candles: leitura provisória com confiança baixa (teto),
        // mesmo já dando para calcular indicadores a partir de 5.
        val provisional = candles.size < MIN_CANDLES_CONFIDENT
        val adjustedConfidence = (smart.confidence * extras.confidenceFactor(trend))
            .coerceIn(0.05, 0.96)
        val confidence = if (provisional) minOf(adjustedConfidence, 0.44) else adjustedConfidence
        val strength = strengthOf(score, trend, expert)
        val votes = Descriptive.votes(candles, expert)
        if (candles.size < MIN_CANDLES_FULL) {
            return Reading(nowMs, candles.size, trend, true, null,
                "Tendência provisória (${trend.name.lowercase()}, força ${strength.name.lowercase()}) com ${candles.size} candles; " +
                "${votes.describe()}; confiança baixa; indicadores aguardam pelo menos $MIN_CANDLES_FULL candles válidos.$detailSuffix",
                strength, votes, score, confidence, expert.regime,
                expert.logLine() + " " + smart.logLine() + " " + refineLog,
                forming, levelTouches, duplicatesRemoved, extras,
                expertFactors = expert.factors, expertWeights = expert.weights)
        }
        val macd = Indicators.macd(closes)
        val ind = IndicatorSet(
            smaFast = Indicators.sma(closes, 5),
            smaSlow = Indicators.sma(closes, 10),
            emaFast = Indicators.ema(closes, 5),
            emaSlow = Indicators.ema(closes, 10),
            rsi = Indicators.rsi(closes, minOf(14, closes.size - 1).coerceAtLeast(2)),
            macd = macd?.macd, macdSignal = macd?.signal, macdHistogram = macd?.histogram,
            support = Indicators.support(candles),
            resistance = Indicators.resistance(candles),
            fibLevels = Indicators.fibonacci(candles),
            breakout = Indicators.breakout(candles),
            consolidation = Indicators.isConsolidation(candles),
            confluence = confluence(candles, closes)
        )
        val summary = buildString {
            if (provisional) append("Tendência provisória (${trend.name.lowercase()}, força ${strength.name.lowercase()}) com ${candles.size} candles; confiança baixa.")
            else append("Tendência ${trend.name.lowercase()} (força ${strength.name.lowercase()}) com ${candles.size} candles.")
            append(" ${votes.describe().replaceFirstChar { it.uppercase() }}.")
            ind.rsi?.let { append(" RSI ${"%.1f".format(it)}.") }
            ind.breakout?.let { append(" $it.") }
            if (ind.consolidation) append(" Faixa estreita: consolidação.")
            if (ind.confluence.isNotEmpty()) append(" Confluência descritiva: ${ind.confluence.joinToString("; ")}.")
            append(detailSuffix)
        }
        return Reading(nowMs, candles.size, trend, provisional, ind, summary, strength, votes, score, confidence, expert.regime,
            expert.logLine() + " " + smart.logLine() + " " + refineLog,
            forming, levelTouches, duplicatesRemoved, extras,
            expertFactors = expert.factors, expertWeights = expert.weights)
    }

    /**
     * Trava descritiva: deslocamento recente forte e consistente dos
     * fechamentos não pode sair com score de sinal oposto por memória/
     * exaustão/suporte. Só atua em movimento claro (>=15% da faixa
     * visível nos últimos 9 candles, inclinação e pressão concordando;
     * 35% deixava "Baixa moderada" com o trecho visível subindo,
     * foto 30/12 17:48);
     * fora isso devolve o score intacto.
     */
    fun guardAgainstVisibleMove(candles: List<Candle>, score: Double): Double {
        if (candles.size < 6) return score
        val recent = candles.takeLast(minOf(9, candles.size))
        val range = (candles.maxOf { it.high } - candles.minOf { it.low })
            .coerceAtLeast(0.01)
        val displacement = (recent.last().close - recent.first().close) / range
        val slope = linearSlope(recent.map { it.close }) * (recent.size - 1) / range
        val pressure = Expert.candlePressure(candles)
        return when {
            displacement <= -0.15 && slope < 0 && pressure < 0 ->
                minOf(score, -0.36)
            displacement >= 0.15 && slope > 0 && pressure > 0 ->
                maxOf(score, 0.36)
            else -> score
        }
    }

    fun trendOf(candles: List<Candle>): Trend {
        if (candles.size < 3) return Trend.INSUFICIENTE
        val expert = Expert.assess(candles)
        val score = (0.75 * expert.score + 0.25 * Descriptive.score(candles)).coerceIn(-1.0, 1.0)
        return trendOf(candles, score, expert)
    }

    /**
     * Limiar adaptativo: em lateral exige pontuação bem maior para sair
     * do Lateral; em tendência forte, sequência consistente já sustenta
     * Alta/Baixa. Confiança baixa também segura a leitura no Lateral.
     */
    fun trendOf(candles: List<Candle>, score: Double, expert: ExpertAssessment): Trend {
        if (candles.size < 3) return Trend.INSUFICIENTE
        var threshold = when (expert.regime) {
            MarketRegime.TENDENCIA_FORTE -> 0.16
            MarketRegime.TENDENCIA -> 0.20
            MarketRegime.CALMO -> 0.22
            MarketRegime.VOLATIL -> 0.30
            MarketRegime.LATERAL -> 0.34
        }
        if (expert.confidence < 0.35) threshold += 0.08
        return when {
            score > threshold -> Trend.ALTA
            score < -threshold -> Trend.BAIXA
            else -> Trend.LATERAL
        }
    }

    /** Força da 1.3, calibrada por regime/confiança do motor expert. */
    fun strengthOf(score: Double, trend: Trend, expert: ExpertAssessment): TrendStrength {
        var strength = Descriptive.strength(score, trend)
        if (expert.regime == MarketRegime.LATERAL && strength == TrendStrength.FORTE)
            strength = TrendStrength.MODERADA
        if (expert.confidence < 0.40 && strength == TrendStrength.FORTE)
            strength = TrendStrength.MODERADA
        if (expert.regime == MarketRegime.TENDENCIA_FORTE &&
            expert.confidence >= 0.65 && abs(score) >= 0.45 &&
            (trend == Trend.ALTA || trend == Trend.BAIXA))
            strength = TrendStrength.FORTE
        return strength
    }

    private fun confluence(candles: List<Candle>, closes: List<Double>): List<String> {
        val notes = mutableListOf<String>()
        val emaF = Indicators.ema(closes, 5); val emaS = Indicators.ema(closes, 10)
        val smaF = Indicators.sma(closes, 5); val smaS = Indicators.sma(closes, 10)
        if (emaF != null && emaS != null && smaF != null && smaS != null) {
            if (emaF > emaS && smaF > smaS) notes += "EMA e SMA curtas acima das longas"
            if (emaF < emaS && smaF < smaS) notes += "EMA e SMA curtas abaixo das longas"
        }
        Indicators.rsi(closes, minOf(14, closes.size - 1).coerceAtLeast(2))?.let {
            if (it >= 70) notes += "RSI em zona alta (${"%.0f".format(it)})"
            if (it <= 30) notes += "RSI em zona baixa (${"%.0f".format(it)})"
        }
        Indicators.macd(closes)?.let {
            notes += if (it.histogram >= 0) "histograma MACD positivo" else "histograma MACD negativo"
        }
        val last = candles.last()
        Indicators.resistance(candles)?.let { if (abs(last.close - it) < 0.02) notes += "preço junto à resistência recente" }
        Indicators.support(candles)?.let { if (abs(last.close - it) < 0.02) notes += "preço junto ao suporte recente" }
        return notes
    }

    fun linearSlope(values: List<Double>): Double {
        val n = values.size
        if (n < 2) return 0.0
        val mx = (n - 1) / 2.0
        val my = values.average()
        var num = 0.0; var den = 0.0
        values.forEachIndexed { i, v -> num += (i - mx) * (v - my); den += (i - mx) * (i - mx) }
        return if (den == 0.0) 0.0 else num / den
    }
}

/** Histórico local de leituras (memória + serialização simples). */
class ReadingHistory(private val maxEntries: Int = 200) {
    private val entries = ArrayDeque<Reading>()
    @Synchronized fun add(r: Reading) {
        entries.addLast(r)
        while (entries.size > maxEntries) entries.removeFirst()
    }
    @Synchronized fun all(): List<Reading> = entries.toList()
    @Synchronized fun size() = entries.size
    @Synchronized fun clear() = entries.clear()
}

/**
 * Backtesting descritivo: compara a tendência lida em cada janela com o
 * movimento dos candles seguintes da própria série detectada. Não gera
 * sinal nem promessa de acerto; é estatística do passado observado.
 */
object Backtester {
    fun run(candles: List<Candle>, window: Int = 10, horizon: Int = 3): BacktestResult {
        if (candles.size < window + horizon) {
            return BacktestResult(0, 0, 0, 0,
                "Amostras insuficientes para backtesting descritivo (mínimo ${window + horizon} candles).")
        }
        var followed = 0; var reversed = 0; var lateral = 0; var samples = 0
        for (end in window until candles.size - horizon + 1) {
            val slice = candles.subList(end - window, end)
            val trend = AnalysisEngine.trendOf(slice)
            val move = candles[end + horizon - 1].close - candles[end - 1].close
            samples++
            when (trend) {
                Trend.LATERAL, Trend.INSUFICIENTE -> lateral++
                Trend.ALTA -> if (move > 0) followed++ else reversed++
                Trend.BAIXA -> if (move < 0) followed++ else reversed++
            }
        }
        return BacktestResult(samples, followed, reversed, lateral,
            "Estatística descritiva do passado detectado; não é sinal nem promessa de resultado.")
    }
}
