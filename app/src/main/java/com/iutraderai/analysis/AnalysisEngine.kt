package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Leitura descritiva dos candles detectados. Sem sinal de entrada,
 * sem recomendação: apenas tendência e indicadores observados.
 */
object AnalysisEngine {

    const val MIN_CANDLES_FULL = 5

    fun analyze(candles: List<Candle>, nowMs: Long = System.currentTimeMillis()): Reading {
        if (candles.size < 3) {
            return Reading(nowMs, candles.size, Trend.INSUFICIENTE, true, null,
                "LEITURA INSUFICIENTE: ${candles.size} candle(s) detectado(s); " +
                "são necessários pelo menos 3 para tendência provisória e $MIN_CANDLES_FULL para indicadores.")
        }
        val closes = candles.map { it.close }
        val trend = trendOf(candles)
        val provisional = candles.size < MIN_CANDLES_FULL
        val score = Descriptive.score(candles)
        val strength = Descriptive.strength(score, trend)
        val votes = Descriptive.votes(candles)
        if (provisional) {
            return Reading(nowMs, candles.size, trend, true, null,
                "Tendência provisória (${trend.name.lowercase()}, força ${strength.name.lowercase()}) com ${candles.size} candles; " +
                "${votes.describe()}; indicadores aguardam pelo menos $MIN_CANDLES_FULL candles válidos.",
                strength, votes, score)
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
            append("Tendência ${trend.name.lowercase()} (força ${strength.name.lowercase()}) com ${candles.size} candles.")
            append(" ${votes.describe().replaceFirstChar { it.uppercase() }}.")
            ind.rsi?.let { append(" RSI ${"%.1f".format(it)}.") }
            ind.breakout?.let { append(" $it.") }
            if (ind.consolidation) append(" Faixa estreita: consolidação.")
            if (ind.confluence.isNotEmpty()) append(" Confluência descritiva: ${ind.confluence.joinToString("; ")}.")
        }
        return Reading(nowMs, candles.size, trend, false, ind, summary, strength, votes, score)
    }

    fun trendOf(candles: List<Candle>): Trend {
        if (candles.size < 3) return Trend.INSUFICIENTE
        val closes = candles.map { it.close }
        val slope = linearSlope(closes.takeLast(minOf(12, closes.size)))
        val up = candles.takeLast(8).count { it.direction == CandleDirection.ALTA }
        val down = candles.takeLast(8).count { it.direction == CandleDirection.BAIXA }
        val emaF = Indicators.ema(closes, 5)
        val emaS = Indicators.ema(closes, 10)
        var score = 0.0
        score += slope * 40
        score += (up - down) * 0.35
        if (emaF != null && emaS != null) score += if (emaF > emaS) 0.6 else -0.6
        return when {
            score > 0.8 -> Trend.ALTA
            score < -0.8 -> Trend.BAIXA
            else -> Trend.LATERAL
        }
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
