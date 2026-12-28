package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Refinamentos internos da 1.7 (sem campo/botão novo na tela, sem sinal):
 * 1) candle em formação separado dos fechados — a leitura principal usa
 *    só os fechados; o em formação é informação à parte (detalhe/log),
 *    para a tendência não virar no meio do candle;
 * 2) toques em suporte/resistência com rejeição e perda de força na
 *    região, de forma descritiva;
 * 3) histórico de consistência das leituras: registro do que aconteceu
 *    nos candles seguintes na própria tela (não é promessa de acerto);
 * + descarte de candle duplicado/fantasma e suavização da força sem
 *   atrasar troca real.
 * Sem economia de bateria/quadros (correção do usuário): a captura e a
 * atualização da janela seguem no ritmo da 1.6.
 */

data class FormingInfo(
    val direction: CandleDirection,
    /** Corpo do candle em formação como fração da faixa visível (0..1). */
    val bodyFraction: Double,
    val close: Double
) {
    fun describe(): String {
        val dir = when (direction) {
            CandleDirection.ALTA -> "de alta"
            CandleDirection.BAIXA -> "de baixa"
            CandleDirection.NEUTRO -> "neutro"
        }
        return "candle em formação $dir (fora da leitura principal)"
    }
    fun logLine(): String =
        "emFormacao=${direction.name} corpoEmFormacao=${"%.3f".format(bodyFraction)}"
}

object ClosedCandles {
    /**
     * Separa fechados x em formação. Num gráfico ao vivo o candle mais à
     * direita é o que ainda está formando. Com poucos candles (<4) não
     * separa, para não zerar a leitura provisória.
     */
    fun split(candles: List<Candle>): Pair<List<Candle>, FormingInfo?> {
        if (candles.size < 4) return candles to null
        val forming = candles.last()
        val range = (candles.maxOf { it.high } - candles.minOf { it.low })
            .coerceAtLeast(1e-9)
        val info = FormingInfo(
            forming.direction,
            (abs(forming.close - forming.open) / range).coerceIn(0.0, 1.0),
            forming.close
        )
        return candles.dropLast(1) to info
    }
}

object CandleDedup {
    /**
     * Remove duplicados/fantasma: dois candles praticamente no mesmo x
     * (centros a menos de 35% da largura média) com OHLC parecido são o
     * mesmo candle detectado duas vezes; fica o de corpo maior.
     */
    fun dedupe(candles: List<Candle>): Pair<List<Candle>, Int> {
        if (candles.size < 2) return candles to 0
        val sorted = candles.sortedBy { it.centerX }
        val out = mutableListOf<Candle>()
        var removed = 0
        for (c in sorted) {
            val prev = out.lastOrNull()
            if (prev != null) {
                val widthRef = maxOf(prev.widthPx, c.widthPx).coerceAtLeast(1)
                val sameSpot = abs(c.centerX - prev.centerX) < 0.35 * widthRef
                val similar = abs(c.close - prev.close) < 0.02 &&
                    abs(c.open - prev.open) < 0.02 &&
                    abs(c.high - prev.high) < 0.03 &&
                    abs(c.low - prev.low) < 0.03
                if (sameSpot && similar) {
                    removed++
                    if (abs(c.close - c.open) > abs(prev.close - prev.open))
                        out[out.lastIndex] = c
                    continue
                }
            }
            out += c
        }
        return out to removed
    }
}

data class LevelTouches(
    val support: Double?,
    val resistance: Double?,
    val supportTouches: Int,
    val resistanceTouches: Int,
    val supportRejections: Int,
    val resistanceRejections: Int,
    /** true quando os corpos junto ao nível vêm encolhendo (perda de força). */
    val supportWeakening: Boolean,
    val resistanceWeakening: Boolean,
    val nearSupport: Boolean,
    val nearResistance: Boolean
) {
    /** Frase descritiva curta para a linha de detalhe existente. */
    fun describe(): String? {
        val parts = mutableListOf<String>()
        if (resistanceTouches >= 2) {
            var p = "resistência tocada ${resistanceTouches}x"
            if (resistanceRejections > 0) p += " com $resistanceRejections rejeição(ões)"
            if (resistanceWeakening) p += ", corpos encolhendo junto a ela (perda de força na região)"
            parts += p
        }
        if (supportTouches >= 2) {
            var p = "suporte tocado ${supportTouches}x"
            if (supportRejections > 0) p += " com $supportRejections rejeição(ões)"
            if (supportWeakening) p += ", corpos encolhendo junto a ele (perda de força na região)"
            parts += p
        }
        return if (parts.isEmpty()) null else parts.joinToString("; ")
    }

    fun logLine(): String =
        "toquesSuporte=$supportTouches rejeicoesSuporte=$supportRejections " +
        "perdaForcaSuporte=$supportWeakening toquesResistencia=$resistanceTouches " +
        "rejeicoesResistencia=$resistanceRejections perdaForcaResistencia=$resistanceWeakening " +
        "pertoSuporte=$nearSupport pertoResistencia=$nearResistance"
}

object LevelTouchCounter {
    /**
     * Conta episódios de toque no suporte (mínimas recentes) e na
     * resistência (máximas recentes). Toque = pavio encostando no nível
     * dentro da tolerância; episódios seguidos contam uma vez. Rejeição =
     * toque em que o fechamento ficou longe do nível (pavio de rejeição).
     * Perda de força = corpos dos toques recentes menores que os dos
     * toques anteriores junto ao mesmo nível.
     */
    fun count(candles: List<Candle>): LevelTouches {
        if (candles.size < 8) return LevelTouches(
            Indicators.support(candles), Indicators.resistance(candles),
            0, 0, 0, 0, false, false, false, false)
        val window = candles.takeLast(40)
        val support = window.minOf { it.low }
        val resistance = window.maxOf { it.high }
        val range = (resistance - support).coerceAtLeast(1e-9)
        val tol = maxOf(0.012, range * 0.045)

        fun episodes(touch: (Candle) -> Boolean): List<List<Candle>> {
            val eps = mutableListOf<MutableList<Candle>>()
            var current: MutableList<Candle>? = null
            for (c in window) {
                if (touch(c)) {
                    if (current == null) { current = mutableListOf(); eps += current }
                    current += c
                } else current = null
            }
            return eps
        }

        val resEps = episodes { it.high >= resistance - tol }
        val supEps = episodes { it.low <= support + tol }

        fun rejections(eps: List<List<Candle>>, level: Double, isResistance: Boolean): Int =
            eps.count { ep ->
                ep.any { c ->
                    // Fechou longe do nível depois de encostar: rejeição.
                    if (isResistance) c.close <= level - tol * 1.2
                    else c.close >= level + tol * 1.2
                }
            }

        fun weakening(eps: List<List<Candle>>): Boolean {
            if (eps.size < 2) return false
            fun avgBody(ep: List<Candle>) =
                ep.map { abs(it.close - it.open) }.average()
            val earlier = eps.dropLast(1).map { avgBody(it) }.average()
            val recent = avgBody(eps.last())
            return earlier > 0.004 && recent < earlier * 0.65
        }

        val lastClose = candles.last().close
        return LevelTouches(
            support, resistance,
            supEps.size, resEps.size,
            rejections(supEps, support, false),
            rejections(resEps, resistance, true),
            weakening(supEps), weakening(resEps),
            abs(lastClose - support) <= tol * 1.5,
            abs(lastClose - resistance) <= tol * 1.5
        )
    }
}

/**
 * Histórico de consistência: cada leitura registrada num candle fechado é
 * conferida depois de [horizon] candles fechados seguintes, comparando o
 * fechamento. Conta quantas vezes a direção lida continuou igual ao
 * movimento seguinte e quantas não. Registro descritivo do passado na
 * tela — sem percentual prometido, sem sinal.
 */
class ConsistencyTracker(private val horizon: Int = 3) {
    private data class Pending(val trend: Trend, val baseClose: Double, val atIndex: Long)

    private val pending = ArrayDeque<Pending>()
    private var lastRecordedIndex = Long.MIN_VALUE
    var evaluated = 0; private set
    var continued = 0; private set
    var notContinued = 0; private set
    var lateralReadings = 0; private set

    @Synchronized fun reset() {
        pending.clear(); lastRecordedIndex = Long.MIN_VALUE
        evaluated = 0; continued = 0; notContinued = 0; lateralReadings = 0
    }

    /**
     * Observa a leitura do quadro. [closedIndex] só avança quando um novo
     * candle fecha (ver CandleSequenceTracker); quadros repetidos do mesmo
     * candle não registram de novo (sem duplicar a contagem).
     */
    @Synchronized fun observe(trend: Trend, closedIndex: Long, lastClosedClose: Double) {
        // Confere pendências que já têm candles seguintes suficientes.
        val it = pending.iterator()
        while (it.hasNext()) {
            val p = it.next()
            if (closedIndex - p.atIndex >= horizon) {
                it.remove()
                evaluated++
                val move = lastClosedClose - p.baseClose
                val eps = 0.004
                val ok = when (p.trend) {
                    Trend.ALTA -> move > eps
                    Trend.BAIXA -> move < -eps
                    Trend.LATERAL -> abs(move) <= eps * 3
                    Trend.INSUFICIENTE -> false
                }
                if (ok) continued++ else notContinued++
            }
        }
        if (trend == Trend.INSUFICIENTE) return
        if (closedIndex == lastRecordedIndex) return
        lastRecordedIndex = closedIndex
        if (trend == Trend.LATERAL) lateralReadings++
        pending.addLast(Pending(trend, lastClosedClose, closedIndex))
        while (pending.size > 120) pending.removeFirst()
    }

    @Synchronized fun summaryLine(): String =
        "consistenciaHistorico avaliadas=$evaluated direcaoContinuou=$continued " +
        "naoContinuou=$notContinued leiturasLaterais=$lateralReadings " +
        "pendentes=${pending.size} (registro descritivo do que aconteceu na tela; " +
        "nao e promessa de acerto)"
}

/**
 * Detecta quando um novo candle fechou comparando a sequência de
 * fechamentos entre quadros: se a sequência atual é a anterior deslocada
 * (rolagem do gráfico), fechou candle novo. Sequência idêntica = nenhum
 * candle novo (quadro repetido/fantasma não conta duas vezes). Sem
 * correspondência (zoom/timeframe/troca de gráfico) só troca a base.
 */
class CandleSequenceTracker {
    private var prevCloses: List<Double> = emptyList()
    var closedIndex = 0L; private set

    @Synchronized fun reset() { prevCloses = emptyList(); closedIndex = 0L }

    /** Devolve quantos candles fecharam desde o quadro anterior. */
    @Synchronized fun observe(closed: List<Candle>): Int {
        if (closed.size < 4) { prevCloses = closed.map { it.close }; return 0 }
        val closes = closed.map { it.close }
        val prev = prevCloses
        prevCloses = closes
        if (prev.size < 4) return 0
        if (closes == prev) return 0
        for (shift in 1..3) {
            if (closes.size <= shift || prev.size <= shift) continue
            val overlap = minOf(closes.size - shift, prev.size - shift)
            if (overlap < 4) continue
            var matches = 0
            for (i in 0 until overlap) {
                if (abs(closes[i] - prev[i + shift]) < 0.006) matches++
            }
            if (matches.toDouble() / overlap >= 0.8) {
                closedIndex += shift
                return shift
            }
        }
        return 0
    }
}

/**
 * Suaviza o rótulo de força entre quadros (EMA do score) para não ficar
 * piscando fraca/moderada, mas troca na hora quando o movimento é real
 * (salto grande de score ou inversão de sinal forte).
 */
class StrengthSmoother(private val alpha: Double = 0.4) {
    private var smoothed: Double? = null

    @Synchronized fun reset() { smoothed = null }

    @Synchronized fun next(score: Double, trend: Trend): TrendStrength {
        val prev = smoothed
        val value = when {
            prev == null -> score
            abs(score - prev) >= 0.35 -> score            // troca real: sem atraso
            (prev >= 0) != (score >= 0) && abs(score) >= 0.30 -> score
            else -> prev + alpha * (score - prev)
        }
        smoothed = value
        return Descriptive.strength(value, trend)
    }
}

/**
 * Extras descritivos da 1.7 (pedidos dele, sem sinal/previsão):
 * rejeição por pavio, força do corpo, divergência preço x RSI, posição
 * na faixa/distância dos níveis e sequência atual. Vão para a linha de
 * detalhe existente, para o log e ajustam só a confiança da leitura.
 */
data class DescriptiveExtras(
    val wickRejections: Int,
    val lastWickRejection: Boolean,
    val avgBodyRatio: Double,
    val bodiesGrowing: Boolean?,
    val rsiDivergence: String?,
    val rangePositionPct: Int?,
    val distToResistanceMoves: Double?,
    val distToSupportMoves: Double?,
    val streak: Int,
    val streakDirection: CandleDirection?
) {
    fun notes(): List<String> {
        val out = mutableListOf<String>()
        if (wickRejections >= 2) out += "rejeição por pavio em $wickRejections dos últimos 5 candles"
        else if (lastWickRejection) out += "pavio longo de rejeição no último candle fechado"
        when (bodiesGrowing) {
            true -> out += "corpos dos candles crescendo"
            false -> out += "corpos dos candles diminuindo"
            null -> {}
        }
        rsiDivergence?.let { out += it }
        rangePositionPct?.let { out += "preço a $it% da faixa recente" }
        if (distToResistanceMoves != null && distToSupportMoves != null) {
            out += "distância ~${"%.1f".format(distToResistanceMoves)} movimentos médios da resistência e ~${"%.1f".format(distToSupportMoves)} do suporte"
        }
        if (streak >= 5 && streakDirection != null) {
            val dir = if (streakDirection == CandleDirection.ALTA) "alta" else "baixa"
            out += "sequência longa: $streak candles seguidos de $dir"
        } else if (streak >= 3 && streakDirection != null) {
            val dir = if (streakDirection == CandleDirection.ALTA) "alta" else "baixa"
            out += "sequência atual de $streak candles de $dir"
        }
        return out
    }

    fun logLine(): String =
        "rejeicaoPavio=$wickRejections pavioUltimo=$lastWickRejection " +
        "corpoMedioFracao=${"%.2f".format(avgBodyRatio)} corposCrescendo=$bodiesGrowing " +
        "divergenciaRsi=${rsiDivergence ?: "nenhuma"} posicaoFaixaPct=$rangePositionPct " +
        "distResistenciaMov=${distToResistanceMoves?.let { "%.1f".format(it) }} " +
        "distSuporteMov=${distToSupportMoves?.let { "%.1f".format(it) }} " +
        "sequencia=$streak sequenciaDirecao=$streakDirection"

    /**
     * Ajuste pequeno da confiança da LEITURA (não é acerto futuro):
     * divergência/pavio contra a direção e sequência muito longa reduzem;
     * corpos crescendo na direção sustentam um pouco.
     */
    fun confidenceFactor(trend: Trend): Double {
        var f = 1.0
        if (rsiDivergence != null) f *= 0.93
        if (wickRejections >= 2) f *= 0.95
        if (streak >= 7) f *= 0.94
        if (bodiesGrowing == true && (trend == Trend.ALTA || trend == Trend.BAIXA)) f *= 1.03
        if (bodiesGrowing == false) f *= 0.97
        return f.coerceIn(0.85, 1.05)
    }
}

object DescriptiveExtrasAnalyzer {
    fun analyze(candles: List<Candle>): DescriptiveExtras {
        if (candles.isEmpty()) return DescriptiveExtras(
            0, false, 0.0, null, null, null, null, null, 0, null)

        fun wickRejection(c: Candle): Boolean {
            val range = (c.high - c.low).coerceAtLeast(1e-9)
            val body = abs(c.close - c.open)
            val upper = c.high - maxOf(c.open, c.close)
            val lower = minOf(c.open, c.close) - c.low
            // Pavio longo contra o movimento: rejeição daquela região.
            val against = when (c.direction) {
                CandleDirection.ALTA -> upper
                CandleDirection.BAIXA -> lower
                CandleDirection.NEUTRO -> maxOf(upper, lower)
            }
            return against > body && against / range >= 0.35
        }
        val recent5 = candles.takeLast(5)
        val wickRejections = recent5.count { wickRejection(it) }
        val lastWick = wickRejection(candles.last())

        fun bodyRatio(c: Candle): Double {
            val range = (c.high - c.low).coerceAtLeast(1e-9)
            return (abs(c.close - c.open) / range).coerceIn(0.0, 1.0)
        }
        val avgBodyRatio = recent5.map { bodyRatio(it) }.average()
        val bodiesGrowing: Boolean? = if (candles.size >= 6) {
            val recentBodies = candles.takeLast(3).map { abs(it.close - it.open) }.average()
            val priorBodies = candles.dropLast(3).takeLast(3)
                .map { abs(it.close - it.open) }.average()
            when {
                priorBodies <= 0.0 -> null
                recentBodies > priorBodies * 1.25 -> true
                recentBodies < priorBodies * 0.75 -> false
                else -> null
            }
        } else null

        // Divergência descritiva preço x RSI entre duas janelas recentes.
        var divergence: String? = null
        if (candles.size >= 24) {
            val closes = candles.map { it.close }
            val window = candles.takeLast(24)
            val firstHalf = window.take(12)
            val secondHalf = window.takeLast(12)
            fun rsiAt(indexInCandles: Int): Double? {
                val period = 9
                if (indexInCandles < period + 1) return null
                return Indicators.rsi(closes.subList(0, indexInCandles + 1), period)
            }
            val base = candles.size - 24
            val hi1Idx = base + firstHalf.indices.maxByOrNull { firstHalf[it].high }!!
            val hi2Idx = base + 12 + secondHalf.indices.maxByOrNull { secondHalf[it].high }!!
            val lo1Idx = base + firstHalf.indices.minByOrNull { firstHalf[it].low }!!
            val lo2Idx = base + 12 + secondHalf.indices.minByOrNull { secondHalf[it].low }!!
            val rHi1 = rsiAt(hi1Idx); val rHi2 = rsiAt(hi2Idx)
            val rLo1 = rsiAt(lo1Idx); val rLo2 = rsiAt(lo2Idx)
            if (candles[hi2Idx].high > candles[hi1Idx].high + 0.005 &&
                rHi1 != null && rHi2 != null && rHi2 < rHi1 - 3.0) {
                divergence = "divergência descritiva preço x RSI no topo " +
                    "(preço fez topo maior, RSI não acompanhou)"
            } else if (candles[lo2Idx].low < candles[lo1Idx].low - 0.005 &&
                rLo1 != null && rLo2 != null && rLo2 > rLo1 + 3.0) {
                divergence = "divergência descritiva preço x RSI no fundo " +
                    "(preço fez fundo menor, RSI não acompanhou)"
            }
        }

        // Posição na faixa recente e distância dos níveis em movimentos médios.
        val rangeCandles = candles.takeLast(30)
        val support = rangeCandles.minOf { it.low }
        val resistance = rangeCandles.maxOf { it.high }
        val range = resistance - support
        val lastClose = candles.last().close
        val positionPct = if (range > 1e-9)
            (((lastClose - support) / range) * 100).toInt().coerceIn(0, 100) else null
        val moves = candles.takeLast(15).zipWithNext { a, b -> abs(b.close - a.close) }
        val avgMove = if (moves.isEmpty()) 0.0 else moves.average()
        val distRes = if (avgMove > 1e-9) (resistance - lastClose) / avgMove else null
        val distSup = if (avgMove > 1e-9) (lastClose - support) / avgMove else null

        // Sequência atual na mesma direção (candles fechados).
        var streak = 0
        var streakDir: CandleDirection? = null
        for (c in candles.asReversed()) {
            if (c.direction == CandleDirection.NEUTRO) break
            if (streakDir == null) streakDir = c.direction
            if (c.direction != streakDir) break
            streak++
        }

        return DescriptiveExtras(
            wickRejections, lastWick, avgBodyRatio, bodiesGrowing,
            divergence, positionPct, distRes, distSup, streak, streakDir)
    }
}
