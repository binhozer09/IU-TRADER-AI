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

    /**
     * Tendência só de exibição, janela curta incluindo o candle em
     * formação: reage no quadro em que o gráfico muda, sem o
     * estabilizador. Nunca alimenta o bot (ele segue com a leitura
     * estabilizada de antes).
     */
    fun displayTrend(candles: List<Candle>): Trend {
        if (candles.size < 3) return Trend.INSUFICIENTE
        // Trecho atual: últimos 5 candles incluindo o em formação, com
        // peso maior nos mais recentes. A janela de 12 ficava presa na
        // subida anterior e mostrava ALTA com o último candle descendo.
        val recent = candles.takeLast(minOf(5, candles.size))
        var weighted = 0.0
        var weights = 0.0
        for (i in 1 until recent.size) {
            val w = (i + 1).toDouble()
            weighted += (recent[i].close - recent[i - 1].close) * w
            weights += w
        }
        val step = if (weights > 0) weighted / weights else 0.0
        val up = recent.count { it.direction == CandleDirection.ALTA }
        val down = recent.count { it.direction == CandleDirection.BAIXA }
        val lastStep = recent.last().close - recent[recent.size - 2].close
        val score = step * 60 + lastStep * 20 + (up - down) * 0.10
        return when {
            score > 0.10 -> Trend.ALTA
            score < -0.10 -> Trend.BAIXA
            else -> Trend.LATERAL
        }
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
 * Motor de sinais por pontuação de confluência.
 *
 * Usa somente OHLC extraído dos candles visíveis. Não presume volume,
 * livro de ofertas ou dados externos que a captura não fornece.
 */
data class TradeSignalDecision(
    val signal: TradeSignal,
    val reason: String,
    val confidence: Int = 0
)

object TradeSignalEngine {
    fun evaluate(candles: List<Candle>, trend: Trend): TradeSignal =
        evaluateDetailed(candles, trend).signal

    fun evaluateDetailed(candles: List<Candle>, trend: Trend): TradeSignalDecision {
        fun wait(reason: String, confidence: Int = 0) =
            TradeSignalDecision(TradeSignal.AGUARDAR, reason, confidence)

        if (candles.size < 20) return wait("aguardando histórico maior (20 candles)")
        if (trend != Trend.ALTA && trend != Trend.BAIXA)
            return wait("mercado sem direção definida")

        val closes = candles.map { it.close }
        val last = candles.last()
        val emaFast = Indicators.ema(closes, 5) ?: return wait("calculando EMA")
        val emaSlow = Indicators.ema(closes, 10) ?: return wait("calculando EMA")
        val smaFast = Indicators.sma(closes, 5) ?: return wait("calculando SMA")
        val smaSlow = Indicators.sma(closes, 10) ?: return wait("calculando SMA")
        if (Indicators.isConsolidation(candles)) return wait("mercado em consolidação")

        val bullish = trend == Trend.ALTA
        val votes = Descriptive.votes(candles)
        val rsi = Indicators.rsi(closes, minOf(14, closes.size - 1).coerceAtLeast(2))
        val macd = Indicators.macd(closes)
        val recent = candles.takeLast(10)
        val avgRange = recent.map { (it.high - it.low).coerceAtLeast(0.0) }.average()
        val avgBody = recent.map { abs(it.close - it.open) }.average()
        val lastRange = (last.high - last.low).coerceAtLeast(0.0000001)
        val bodyRatio = abs(last.close - last.open) / lastRange
        val candleAligned = if (bullish) last.close > last.open else last.close < last.open
        val emaAligned = if (bullish) emaFast > emaSlow else emaFast < emaSlow
        val smaAligned = if (bullish) smaFast > smaSlow else smaFast < smaSlow
        val priceAligned = if (bullish) last.close > emaFast else last.close < emaFast
        val rsiAligned = rsi == null || if (bullish) rsi >= 50.0 else rsi <= 50.0
        val macdAligned = macd == null || if (bullish) macd.histogram > 0.0 else macd.histogram < 0.0
        val voteCount = if (bullish) votes.alta else votes.baixa
        val opposingVotes = if (bullish) votes.baixa else votes.alta

        // Evita perseguir um candle excepcionalmente esticado em relação
        // ao tamanho recente dos candles, sem bloquear tendências graduais.
        val extension = if (avgRange > 0.0) abs(last.close - emaFast) / avgRange else 0.0
        if (extension > 2.8) return wait("preço muito esticado; aguardando correção")

        // Pontuação ponderada: tendência, estrutura, momentum e candle.
        var points = 0
        if ((if (bullish) trend == Trend.ALTA else trend == Trend.BAIXA) &&
            Descriptive.strength(Descriptive.score(candles), trend) != TrendStrength.FRACA) points += 15
        if (emaAligned) points += 15
        if (smaAligned) points += 10
        if (priceAligned) points += 10
        if (rsiAligned && rsi != null) points += 10
        if (macdAligned && macd != null) points += 10
        if (voteCount >= 3 && voteCount > opposingVotes) points += 15
        if (candleAligned && bodyRatio >= 0.45) points += 10
        if (avgBody > 0.0 && abs(last.close - last.open) >= avgBody * 0.55) points += 5

        val breakout = Indicators.breakout(candles)
        val breakoutAligned = breakout?.let {
            if (bullish) it.contains("acima") else it.contains("abaixo")
        } ?: false
        if (breakoutAligned) points += 5

        val details = "pontuação $points/100"
        if (!emaAligned || !smaAligned)
            return wait("médias ainda não confirmam a direção ($details)", points)
        if (!priceAligned)
            return wait("preço ainda não confirmou a média rápida ($details)", points)
        if (!candleAligned || bodyRatio < 0.30)
            return wait("aguardando candle com corpo e direção confirmados ($details)", points)
        if (!rsiAligned) return wait("RSI ainda contraria o movimento ($details)", points)
        if (!macdAligned) return wait("MACD ainda contraria o movimento ($details)", points)
        if (voteCount < 3 || voteCount <= opposingVotes)
            return wait("confluência insuficiente; há sinais divergentes ($details)", points)
        if (points < 70) return wait("qualidade da entrada abaixo do mínimo ($details)", points)

        val label = if (bullish) "COMPRA" else "VENDA"
        val setup = if (breakoutAligned) "rompimento confirmado" else "tendência e momentum alinhados"
        return TradeSignalDecision(
            if (bullish) TradeSignal.COMPRA else TradeSignal.VENDA,
            "$label: $setup ($details)",
            points
        )
    }
}
