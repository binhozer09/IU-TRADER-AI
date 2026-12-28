package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Força/confluência descritivas e estabilidade da leitura.
 * Descreve o gráfico já observado; não prevê próximo candle,
 * não é sinal de entrada nem recomendação de comprar/vender.
 */
object Descriptive {
    /** Pontuação -1..1: inclinação, EMA, proporção de candles, topos/fundos. */
    fun score(candles: List<Candle>): Double {
        if (candles.size < 3) return 0.0
        val closes = candles.map { it.close }
        val slope = AnalysisEngine.linearSlope(closes.takeLast(minOf(12, closes.size)))
        var s = (slope * 30).coerceIn(-1.0, 1.0) * 0.40
        val emaF = Indicators.ema(closes, 5); val emaS = Indicators.ema(closes, 10)
        if (emaF != null && emaS != null) s += ((emaF - emaS) * 8).coerceIn(-1.0, 1.0) * 0.25
        val last = candles.takeLast(10)
        val up = last.count { it.direction == CandleDirection.ALTA }
        val down = last.count { it.direction == CandleDirection.BAIXA }
        if (up + down > 0) s += ((up - down).toDouble() / (up + down)) * 0.20
        // Sequência de topos/fundos: compara metades recentes.
        val half = candles.takeLast(minOf(12, candles.size))
        if (half.size >= 6) {
            val a = half.take(half.size / 2); val b = half.drop(half.size / 2)
            val highs = (b.maxOf { it.high } - a.maxOf { it.high })
            val lows = (b.minOf { it.low } - a.minOf { it.low })
            s += ((highs + lows) * 2).coerceIn(-1.0, 1.0) * 0.15
        }
        return s.coerceIn(-1.0, 1.0)
    }

    fun strength(score: Double, trend: Trend): TrendStrength = when {
        trend == Trend.INSUFICIENTE -> TrendStrength.INDEFINIDA
        trend == Trend.LATERAL -> if (abs(score) < 0.15) TrendStrength.FRACA else TrendStrength.MODERADA
        abs(score) >= 0.55 -> TrendStrength.FORTE
        abs(score) >= 0.32 -> TrendStrength.MODERADA
        else -> TrendStrength.FRACA
    }

    fun votes(candles: List<Candle>): ConfluenceVotes {
        var alta = 0; var baixa = 0; var lateral = 0
        fun vote(v: Int) { when { v > 0 -> alta++; v < 0 -> baixa++; else -> lateral++ } }
        val closes = candles.map { it.close }
        val emaF = Indicators.ema(closes, 5); val emaS = Indicators.ema(closes, 10)
        if (emaF != null && emaS != null) vote(if (abs(emaF - emaS) < 0.005) 0 else if (emaF > emaS) 1 else -1)
        val smaF = Indicators.sma(closes, 5); val smaS = Indicators.sma(closes, 10)
        if (smaF != null && smaS != null) vote(if (abs(smaF - smaS) < 0.005) 0 else if (smaF > smaS) 1 else -1)
        Indicators.rsi(closes, minOf(14, closes.size - 1).coerceAtLeast(2))?.let {
            vote(when { it > 55 -> 1; it < 45 -> -1; else -> 0 })
        }
        Indicators.macd(closes)?.let { vote(if (abs(it.histogram) < 0.0005) 0 else if (it.histogram > 0) 1 else -1) }
        when (Indicators.breakout(candles)) {
            null -> {}
            else -> vote(if (Indicators.breakout(candles)!!.contains("acima")) 1 else -1)
        }
        if (Indicators.isConsolidation(candles)) lateral++
        val last = candles.lastOrNull()
        if (last != null) {
            val res = Indicators.resistance(candles); val sup = Indicators.support(candles)
            if (res != null && sup != null && res > sup) {
                val pos = (last.close - sup) / (res - sup)
                vote(when { pos > 0.65 -> 1; pos < 0.35 -> -1; else -> 0 })
            }
        }
        return ConfluenceVotes(alta, baixa, lateral)
    }
}

/**
 * Histerese: troca Alta<->Baixa só após quadros consecutivos na direção
 * oposta com margem; leitura dividida vira Lateral em vez de flipar.
 */
class TrendStabilizer(private val confirmFrames: Int = 3) {
    private var shown: Trend = Trend.INSUFICIENTE
    private var pending: Trend? = null
    private var pendingCount = 0
    @Synchronized fun reset() { shown = Trend.INSUFICIENTE; pending = null; pendingCount = 0 }
    @Synchronized fun next(raw: Trend, score: Double): Trend {
        if (raw == Trend.INSUFICIENTE) return shown.takeIf { it != Trend.INSUFICIENTE } ?: raw
        // Dividido: pontuação fraca não sustenta Alta/Baixa.
        val effective = if ((raw == Trend.ALTA || raw == Trend.BAIXA) && abs(score) < 0.18) Trend.LATERAL else raw
        if (shown == Trend.INSUFICIENTE || effective == shown) {
            shown = effective; pending = null; pendingCount = 0; return shown
        }
        val opposite = (shown == Trend.ALTA && effective == Trend.BAIXA) ||
            (shown == Trend.BAIXA && effective == Trend.ALTA)
        val needed = if (opposite) confirmFrames else 2
        if (pending == effective) pendingCount++ else { pending = effective; pendingCount = 1 }
        if (pendingCount >= needed) { shown = effective; pending = null; pendingCount = 0 }
        return shown
    }
}


/**
 * Identifica oportunidades somente quando tendência, médias, candle e
 * confluência apontam para o mesmo lado. Não é previsão nem garantia.
 */
data class TradeSignalDecision(val signal: TradeSignal, val reason: String)

/** Confirmação objetiva do sinal; RSI extremo não bloqueia momentum alinhado. */
object TradeSignalEngine {
    fun evaluate(candles: List<Candle>, trend: Trend): TradeSignal =
        evaluateDetailed(candles, trend).signal

    fun evaluateDetailed(candles: List<Candle>, trend: Trend): TradeSignalDecision {
        fun wait(reason: String) = TradeSignalDecision(TradeSignal.AGUARDAR, reason)
        if (candles.size < 10) return wait("aguardando 10 candles válidos")
        if (trend != Trend.ALTA && trend != Trend.BAIXA) return wait("tendência ainda lateral")
        val score = Descriptive.score(candles)
        val strength = Descriptive.strength(score, trend)
        if (strength != TrendStrength.MODERADA && strength != TrendStrength.FORTE)
            return wait("tendência ainda sem força suficiente")
        val closes = candles.map { it.close }
        val emaFast = Indicators.ema(closes, 5) ?: return wait("calculando EMA")
        val emaSlow = Indicators.ema(closes, 10) ?: return wait("calculando EMA")
        val smaFast = Indicators.sma(closes, 5) ?: return wait("calculando SMA")
        val smaSlow = Indicators.sma(closes, 10) ?: return wait("calculando SMA")
        if (Indicators.isConsolidation(candles)) return wait("mercado em consolidação")
        val votes = Descriptive.votes(candles)
        val last = candles.last()
        val rsi = Indicators.rsi(closes, minOf(14, closes.size - 1).coerceAtLeast(2))
        val macd = Indicators.macd(closes)
        return when (trend) {
            Trend.ALTA -> {
                if (emaFast <= emaSlow || smaFast <= smaSlow) return wait("aguardando alinhamento das médias para COMPRA")
                if (last.direction != CandleDirection.ALTA) return wait("aguardando candle comprador")
                if (votes.alta < 3 || votes.alta - votes.baixa < 1) return wait("confluência compradora ainda baixa (${votes.alta} confirmações)")
                if (rsi != null && rsi < 50.0) return wait("momentum ainda não confirmou COMPRA")
                if (macd != null && macd.histogram <= 0.0) return wait("aguardando MACD comprador")
                TradeSignalDecision(TradeSignal.COMPRA, "confirmação compradora alinhada")
            }
            Trend.BAIXA -> {
                if (emaFast >= emaSlow || smaFast >= smaSlow) return wait("aguardando alinhamento das médias para VENDA")
                if (last.direction != CandleDirection.BAIXA) return wait("aguardando candle vendedor")
                if (votes.baixa < 3 || votes.baixa - votes.alta < 1) return wait("confluência vendedora ainda baixa (${votes.baixa} confirmações)")
                if (rsi != null && rsi > 50.0) return wait("momentum ainda não confirmou VENDA")
                if (macd != null && macd.histogram >= 0.0) return wait("aguardando MACD vendedor")
                TradeSignalDecision(TradeSignal.VENDA, "confirmação vendedora alinhada")
            }
            else -> wait("tendência lateral")
        }
    }
}