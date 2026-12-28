package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Motor interno "expert" da leitura descritiva.
 *
 * Nada aqui aparece como campo novo na tela: ele só deixa Tendência,
 * Leitura e Confirmação mais inteligentes por dentro — ponderação
 * adaptativa conforme o regime do gráfico, estrutura de topos/fundos,
 * momento/aceleração, filtro de ruído (candle isolado contrário pesa
 * pouco) e confiança calibrada da LEITURA (qualidade dos dados e
 * concordância entre fatores). Não prevê o próximo candle, não é
 * sinal de entrada, não recomenda comprar/vender e não promete acerto.
 */
enum class MarketRegime { TENDENCIA_FORTE, TENDENCIA, LATERAL, VOLATIL, CALMO }

data class ExpertAssessment(
    /** Pontuação direcional -1..1 já ponderada e com ruído filtrado. */
    val score: Double,
    /** Confiança da leitura 0..1 (qualidade/concordância, não acerto futuro). */
    val confidence: Double,
    val regime: MarketRegime,
    /** Fatores normalizados -1..1 que entraram no cálculo. */
    val factors: Map<String, Double>,
    /** Pesos efetivos usados (mudam conforme o regime). */
    val weights: Map<String, Double>,
    val structure: Double,
    val momentum: Double,
    val acceleration: Double,
    val volatility: Double,
    val efficiency: Double,
    val agreement: Double
) {
    fun logLine(): String {
        val f = factors.entries.joinToString(",") { "${it.key}=${"%.2f".format(it.value)}" }
        val w = weights.entries.joinToString(",") { "${it.key}=${"%.2f".format(it.value)}" }
        return "expert regime=$regime score=${"%.3f".format(score)} confiancaLeitura=${"%.2f".format(confidence)} " +
            "estrutura=${"%.2f".format(structure)} momento=${"%.2f".format(momentum)} " +
            "aceleracao=${"%.2f".format(acceleration)} volatilidade=${"%.4f".format(volatility)} " +
            "eficiencia=${"%.2f".format(efficiency)} concordancia=${"%.2f".format(agreement)} fatores=[$f] pesos=[$w]"
    }
}

object Expert {

    fun assess(candles: List<Candle>): ExpertAssessment {
        if (candles.size < 3) {
            return ExpertAssessment(0.0, 0.0, MarketRegime.LATERAL, emptyMap(), emptyMap(),
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val closes = candles.map { it.close }
        val range = (candles.maxOf { it.high } - candles.minOf { it.low }).coerceAtLeast(0.01)
        val vol = volatility(candles)
        val eff = efficiency(closes.takeLast(minOf(16, closes.size)))
        val adx = directionalStrength(candles)
        val consolidation = Indicators.isConsolidation(candles)
        val regime = regimeOf(eff, adx, vol, consolidation, candles.size)

        val structure = structureScore(candles)
        val momentum = momentumScore(candles)
        val accel = accelerationScore(candles)

        val factors = linkedMapOf<String, Double>()
        // Inclinação em várias janelas: a curta reage, a longa confirma.
        val slope = 0.45 * normSlope(closes, 6) + 0.35 * normSlope(closes, 12) +
            0.20 * normSlope(closes, 24)
        factors["inclinacao"] = slope.coerceIn(-1.0, 1.0)
        Indicators.ema(closes, 5)?.let { f ->
            Indicators.ema(closes, 10)?.let { s ->
                factors["ema"] = ((f - s) / (range * 0.35)).coerceIn(-1.0, 1.0)
            }
        }
        Indicators.sma(closes, 5)?.let { f ->
            Indicators.sma(closes, 10)?.let { s ->
                factors["sma"] = ((f - s) / (range * 0.35)).coerceIn(-1.0, 1.0)
            }
        }
        Indicators.rsi(closes, minOf(14, closes.size - 1).coerceAtLeast(2))?.let { rsi ->
            // RSI saturado em tendência forte não vira "reversão": só achata.
            var v = (rsi - 50.0) / 50.0
            if (regime == MarketRegime.TENDENCIA_FORTE) v *= 0.55
            factors["rsi"] = v.coerceIn(-1.0, 1.0)
        }
        Indicators.macd(closes)?.let { m ->
            factors["macd"] = (m.histogram / (range * 0.08)).coerceIn(-1.0, 1.0)
        }
        factors["candles"] = candlePressure(candles)
        factors["estrutura"] = structure
        factors["momento"] = momentum
        factors["exaustao"] = exhaustionScore(candles)
        factors["aceleracao"] = accel
        Indicators.breakout(candles)?.let { b ->
            // Rompimento só pesa se o candle que rompeu tem corpo de verdade.
            val last = candles.last()
            val body = abs(last.close - last.open)
            val avgBody = candles.takeLast(10).map { abs(it.close - it.open) }.average()
            val conviction = if (avgBody <= 0) 0.5 else (body / avgBody).coerceIn(0.3, 1.2) / 1.2
            factors["rompimento"] = (if (b.contains("acima")) 1.0 else -1.0) * conviction
        }
        val sup = Indicators.support(candles); val res = Indicators.resistance(candles)
        if (sup != null && res != null && res > sup) {
            val pos = (closes.last() - sup) / (res - sup)
            // Posição na faixa: em lateral, extremo é exaustão (pesa ao
            // contrário, leitura de retorno à faixa); em tendência, é força.
            factors["suporteResistencia"] = when (regime) {
                MarketRegime.LATERAL -> ((0.5 - pos) * 1.2).coerceIn(-1.0, 1.0)
                else -> ((pos - 0.5) * 1.4).coerceIn(-1.0, 1.0)
            }
        }

        val weights = weightsFor(regime, factors.keys)
        var num = 0.0; var den = 0.0
        for ((k, v) in factors) {
            val w = weights[k] ?: 0.0
            num += v * w; den += w
        }
        var score = if (den == 0.0) 0.0 else num / den
        // Em lateral/consolidação a leitura direcional é encolhida para
        // perto de zero: o gráfico não está indo para lado nenhum.
        if (regime == MarketRegime.LATERAL) score *= 0.45
        if (consolidation) score *= 0.7
        score = score.coerceIn(-1.0, 1.0)

        val agreement = agreement(factors, weights, score)
        val confidence = confidence(candles.size, agreement, regime, vol, eff)
        return ExpertAssessment(score, confidence, regime, factors, weights,
            structure, momentum, accel, vol, eff, agreement)
    }

    /** Pesos por regime: quem manda muda com o comportamento do gráfico. */
    fun weightsFor(regime: MarketRegime, available: Set<String>): Map<String, Double> {
        val base = when (regime) {
            MarketRegime.TENDENCIA_FORTE -> mapOf(
                "inclinacao" to 1.3, "estrutura" to 1.3, "ema" to 1.1, "momento" to 1.0,
                "candles" to 0.8, "sma" to 0.7, "macd" to 0.7, "aceleracao" to 0.6,
                "rompimento" to 0.9, "rsi" to 0.35, "suporteResistencia" to 0.3, "exaustao" to 0.7)
            MarketRegime.TENDENCIA -> mapOf(
                "inclinacao" to 1.1, "estrutura" to 1.1, "ema" to 1.0, "momento" to 0.9,
                "candles" to 0.8, "sma" to 0.8, "macd" to 0.8, "aceleracao" to 0.6,
                "rompimento" to 0.9, "rsi" to 0.55, "suporteResistencia" to 0.45, "exaustao" to 0.7)
            MarketRegime.LATERAL -> mapOf(
                "inclinacao" to 0.45, "estrutura" to 0.8, "ema" to 0.45, "momento" to 0.4,
                "candles" to 0.5, "sma" to 0.45, "macd" to 0.45, "aceleracao" to 0.3,
                "rompimento" to 1.1, "rsi" to 0.8, "suporteResistencia" to 1.0, "exaustao" to 0.7)
            MarketRegime.VOLATIL -> mapOf(
                "inclinacao" to 1.0, "estrutura" to 1.2, "ema" to 0.9, "momento" to 0.45,
                "candles" to 0.45, "sma" to 0.9, "macd" to 0.5, "aceleracao" to 0.3,
                "rompimento" to 0.6, "rsi" to 0.4, "suporteResistencia" to 0.5, "exaustao" to 0.7)
            MarketRegime.CALMO -> mapOf(
                "inclinacao" to 0.9, "estrutura" to 1.0, "ema" to 1.15, "momento" to 0.7,
                "candles" to 0.7, "sma" to 1.05, "macd" to 0.85, "aceleracao" to 0.5,
                "rompimento" to 0.8, "rsi" to 0.6, "suporteResistencia" to 0.55, "exaustao" to 0.7)
        }
        return base.filterKeys { it in available }
    }

    fun regimeOf(efficiency: Double, adx: Double, volatility: Double,
                 consolidation: Boolean, candleCount: Int): MarketRegime = when {
        consolidation || efficiency < 0.16 -> MarketRegime.LATERAL
        efficiency >= 0.48 || adx >= 30.0 -> MarketRegime.TENDENCIA_FORTE
        volatility >= 0.035 && efficiency < 0.34 -> MarketRegime.VOLATIL
        volatility <= 0.008 && candleCount >= 10 -> MarketRegime.CALMO
        efficiency >= 0.30 || adx >= 20.0 -> MarketRegime.TENDENCIA
        else -> MarketRegime.LATERAL
    }

    /** Eficiência do deslocamento: 1 = foi reto, 0 = andou e voltou. */
    fun efficiency(closes: List<Double>): Double {
        if (closes.size < 3) return 0.0
        val path = closes.zipWithNext { a, b -> abs(b - a) }.sum()
        if (path <= 0.0) return 0.0
        return (abs(closes.last() - closes.first()) / path).coerceIn(0.0, 1.0)
    }

    /** Força direcional tipo ADX (0..100) a partir de topos/fundos reais. */
    fun directionalStrength(candles: List<Candle>): Double {
        if (candles.size < 8) return 0.0
        var plusDm = 0.0; var minusDm = 0.0; var tr = 0.0
        val recent = candles.takeLast(minOf(15, candles.size))
        for (i in 1 until recent.size) {
            val up = recent[i].high - recent[i - 1].high
            val down = recent[i - 1].low - recent[i].low
            if (up > down && up > 0) plusDm += up
            if (down > up && down > 0) minusDm += down
            tr += maxOf(recent[i].high - recent[i].low,
                abs(recent[i].high - recent[i - 1].close),
                abs(recent[i].low - recent[i - 1].close))
        }
        if (tr <= 0.0) return 0.0
        val plusDi = 100.0 * plusDm / tr
        val minusDi = 100.0 * minusDm / tr
        val sum = plusDi + minusDi
        if (sum <= 0.0) return 0.0
        return 100.0 * abs(plusDi - minusDi) / sum
    }

    /** Amplitude média normalizada dos candles recentes. */
    fun volatility(candles: List<Candle>): Double {
        if (candles.isEmpty()) return 0.0
        val recent = candles.takeLast(minOf(14, candles.size))
        return recent.map { it.high - it.low }.average()
    }

    /**
     * Estrutura: pivôs de topo/fundo (janela 2). Topo mais alto + fundo
     * mais alto = estrutura de alta; o contrário, de baixa; misturado,
     * perto de zero. Recência pesa mais que pivô antigo.
     */
    fun structureScore(candles: List<Candle>): Double {
        if (candles.size < 7) {
            // Sem pivôs suficientes, volta à comparação de metades da 1.3.
            val half = candles.takeLast(minOf(12, candles.size))
            if (half.size < 6) return 0.0
            val a = half.take(half.size / 2); val b = half.drop(half.size / 2)
            val highs = b.maxOf { it.high } - a.maxOf { it.high }
            val lows = b.minOf { it.low } - a.minOf { it.low }
            return ((highs + lows) * 2).coerceIn(-1.0, 1.0)
        }
        val highs = mutableListOf<Double>(); val lows = mutableListOf<Double>()
        for (i in 2 until candles.size - 2) {
            val c = candles[i]
            if (c.high >= candles[i - 1].high && c.high >= candles[i - 2].high &&
                c.high >= candles[i + 1].high && c.high >= candles[i + 2].high) highs += c.high
            if (c.low <= candles[i - 1].low && c.low <= candles[i - 2].low &&
                c.low <= candles[i + 1].low && c.low <= candles[i + 2].low) lows += c.low
        }
        fun sequence(values: List<Double>): Double {
            if (values.size < 2) return 0.0
            var num = 0.0; var den = 0.0
            for (i in 1 until values.size) {
                val w = 0.6 + 0.4 * i / (values.size - 1).coerceAtLeast(1)
                num += ((values[i] - values[i - 1]) * 6).coerceIn(-1.0, 1.0) * w
                den += w
            }
            return if (den == 0.0) 0.0 else num / den
        }
        val h = sequence(highs.takeLast(5)); val l = sequence(lows.takeLast(5))
        if (highs.size < 2 && lows.size < 2) return structureScore(candles.takeLast(6))
        return (0.5 * h + 0.5 * l).coerceIn(-1.0, 1.0)
    }

    /** Momento: deslocamento recente normalizado pela volatilidade. */
    fun momentumScore(candles: List<Candle>): Double {
        if (candles.size < 5) return 0.0
        val closes = candles.map { it.close }
        val vol = volatility(candles).coerceAtLeast(0.004)
        val recent = closes.last() - closes[maxOf(0, closes.size - 6)]
        val prior = closes[maxOf(0, closes.size - 6)] - closes[maxOf(0, closes.size - 12)]
        return (0.7 * (recent / (vol * 4)) + 0.3 * (prior / (vol * 4))).coerceIn(-1.0, 1.0)
    }

    /** Aceleração: inclinação curta menos inclinação anterior. */
    fun accelerationScore(candles: List<Candle>): Double {
        if (candles.size < 10) return 0.0
        val closes = candles.map { it.close }
        val now = normSlope(closes, 6)
        val before = normSlope(closes.dropLast(6), 6)
        return ((now - before) * 0.9).coerceIn(-1.0, 1.0)
    }

    /**
     * Pressão dos candles com filtro de ruído: corpo maior e candle mais
     * recente pesam mais; candle isolado contrário a uma sequência pesa
     * só 1/4 (não derruba a leitura sozinho).
     */
    fun candlePressure(candles: List<Candle>): Double {
        val recent = candles.takeLast(12)
        if (recent.isEmpty()) return 0.0
        val avgBody = recent.map { abs(it.close - it.open) }.average().coerceAtLeast(0.001)
        var num = 0.0; var den = 0.0
        recent.forEachIndexed { i, c ->
            val dir = when (c.direction) {
                CandleDirection.ALTA -> 1.0
                CandleDirection.BAIXA -> -1.0
                CandleDirection.NEUTRO -> 0.0
            }
            if (dir == 0.0) return@forEachIndexed
            var w = (0.5 + 0.5 * (i + 1) / recent.size) *
                (abs(c.close - c.open) / avgBody).coerceIn(0.35, 1.8)
            // Isolado: vizinhos dos dois lados (ou sequência anterior, se
            // for o último) apontam para o outro lado.
            val prev = recent.getOrNull(i - 1)?.direction
            val next = recent.getOrNull(i + 1)?.direction
            val opposite = if (c.direction == CandleDirection.ALTA)
                CandleDirection.BAIXA else CandleDirection.ALTA
            val isolated = if (next != null) prev == opposite && next == opposite
                else prev == opposite &&
                    recent.getOrNull(i - 2)?.direction == opposite &&
                    recent.getOrNull(i - 3)?.direction == opposite
            if (isolated) w *= 0.25
            num += dir * w; den += w
        }
        return if (den == 0.0) 0.0 else (num / den).coerceIn(-1.0, 1.0)
    }

    /**
     * Exaustão/rejeição em suporte/resistência: perto da resistência com
     * pavios superiores longos e corpos encolhendo = rejeição (fator
     * negativo); perto do suporte com pavios inferiores longos =
     * rejeição da queda (fator positivo). Longe dos extremos, perto de 0.
     * É descrição do gráfico já formado, não gatilho de entrada.
     */
    fun exhaustionScore(candles: List<Candle>): Double {
        if (candles.size < 8) return 0.0
        val sup = Indicators.support(candles) ?: return 0.0
        val res = Indicators.resistance(candles) ?: return 0.0
        if (res <= sup) return 0.0
        val recent = candles.takeLast(6)
        // Proximidade pelo toque recente no extremo (o preco ja pode
        // ter recuado depois da rejeicao).
        val posHigh = (recent.maxOf { it.high } - sup) / (res - sup)
        val posLow = (recent.minOf { it.low } - sup) / (res - sup)
        val pos = (candles.last().close - sup) / (res - sup)
        val avgRange = recent.map { it.high - it.low }.average().coerceAtLeast(0.001)
        val upperWick = recent.map { it.high - maxOf(it.open, it.close) }.average() / avgRange
        val lowerWick = recent.map { minOf(it.open, it.close) - it.low }.average() / avgRange
        val bodies = recent.map { abs(it.close - it.open) }
        val shrinking = if (bodies.size >= 4) {
            val first = bodies.take(3).average(); val last = bodies.takeLast(3).average()
            if (first <= 0) 0.0 else ((first - last) / first).coerceIn(-1.0, 1.0)
        } else 0.0
        var score = 0.0
        if (posHigh >= 0.85 && pos >= 0.55) { // tocou a resistência e recuou
            val near = ((posHigh - 0.85) / 0.15).coerceIn(0.0, 1.0)
            score -= near * (0.55 * (upperWick * 2).coerceIn(0.0, 1.0) +
                0.45 * shrinking.coerceAtLeast(0.0))
        }
        if (posLow <= 0.15 && pos <= 0.45) { // tocou o suporte e reagiu
            val near = ((0.15 - posLow) / 0.15).coerceIn(0.0, 1.0)
            score += near * (0.55 * (lowerWick * 2).coerceIn(0.0, 1.0) +
                0.45 * shrinking.coerceAtLeast(0.0))
        }
        return score.coerceIn(-1.0, 1.0)
    }

    /** Concordância ponderada dos fatores com o sinal final (0..1). */
    fun agreement(factors: Map<String, Double>, weights: Map<String, Double>,
                  score: Double): Double {
        if (factors.isEmpty() || score == 0.0) return 0.5
        var agree = 0.0; var total = 0.0
        for ((k, v) in factors) {
            val w = weights[k] ?: continue
            total += w
            val same = (v > 0.03 && score > 0) || (v < -0.03 && score < 0)
            val neutral = abs(v) <= 0.03
            agree += w * when { same -> 1.0; neutral -> 0.5; else -> 0.0 }
        }
        return if (total == 0.0) 0.5 else (agree / total).coerceIn(0.0, 1.0)
    }

    /**
     * Confiança da leitura: mais candles, fatores concordando e regime
     * claro sobem; volatilidade extrema e lateral confuso descem.
     * É qualidade da leitura do gráfico já visto, nunca chance de acerto.
     */
    fun confidence(candleCount: Int, agreement: Double, regime: MarketRegime,
                   volatility: Double, efficiency: Double): Double {
        val data = (candleCount / 24.0).coerceIn(0.0, 1.0)
        var c = 0.18 + 0.34 * data + 0.34 * agreement + 0.14 * efficiency
        when (regime) {
            MarketRegime.TENDENCIA_FORTE -> c += 0.05
            MarketRegime.LATERAL -> c -= 0.06
            MarketRegime.VOLATIL -> c -= 0.09
            else -> {}
        }
        if (volatility >= 0.05) c -= 0.05
        // Poucos candles visíveis: confiança da leitura fica baixa.
        if (candleCount < 5) c = minOf(c, 0.42)
        else if (candleCount < 8) c = minOf(c, 0.44)
        return c.coerceIn(0.05, 0.96)
    }

    private fun normSlope(closes: List<Double>, window: Int): Double {
        if (closes.size < 3) return 0.0
        val slice = closes.takeLast(minOf(window, closes.size))
        val slope = AnalysisEngine.linearSlope(slice)
        // Inclinação por candle em unidades da região: 0.02/candle já é forte.
        return (slope / 0.02).coerceIn(-1.0, 1.0)
    }
}

/**
 * Estabilidade entre quadros: quanto a leitura vem se repetindo sem
 * flipar. Alimenta a confiança exibida na linha Confirmação existente.
 */
class ReadingStability(private val maxFrames: Int = 12) {
    private val scores = ArrayDeque<Double>()
    private val trends = ArrayDeque<Trend>()

    @Synchronized fun reset() { scores.clear(); trends.clear() }

    /** Registra o quadro e devolve a estabilidade 0..1 até aqui. */
    @Synchronized fun record(trend: Trend, score: Double): Double {
        if (trend == Trend.INSUFICIENTE) return stability()
        scores.addLast(score); trends.addLast(trend)
        while (scores.size > maxFrames) { scores.removeFirst(); trends.removeFirst() }
        return stability()
    }

    @Synchronized fun stability(): Double {
        if (trends.size < 2) return 0.6
        val dominant = trends.groupingBy { it }.eachCount().values.max()
        val sameTrend = dominant.toDouble() / trends.size
        val mean = scores.average()
        val sd = sqrt(scores.map { (it - mean) * (it - mean) }.average())
        val calm = (1.0 - sd / 0.45).coerceIn(0.0, 1.0)
        return (0.65 * sameTrend + 0.35 * calm).coerceIn(0.0, 1.0)
    }
}
