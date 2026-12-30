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

    fun votes(candles: List<Candle>): ConfluenceVotes = votes(candles, null)

    /**
     * Votos da 1.3 (EMA, SMA, RSI, MACD, rompimento, consolidação,
     * suporte/resistência) mais estrutura e momento do motor expert,
     * quando ele é passado. Continua sendo só a contagem descritiva
     * exibida na linha Confirmação existente.
     */
    fun votes(candles: List<Candle>, expert: ExpertAssessment?): ConfluenceVotes {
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
        if (expert != null) {
            vote(when { expert.structure > 0.18 -> 1; expert.structure < -0.18 -> -1; else -> 0 })
            vote(when { expert.momentum > 0.18 -> 1; expert.momentum < -0.18 -> -1; else -> 0 })
            if (expert.regime == MarketRegime.LATERAL) lateral++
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

    /**
     * Versão adaptativa: em lateral/volátil ou com confiança baixa exige
     * mais quadros consistentes para trocar; com pontuação forte e
     * confiança alta, dois quadros consistentes já trocam. Um quadro
     * isolado contrário nunca troca sozinho.
     */
    @Synchronized fun next(raw: Trend, score: Double, regime: MarketRegime?,
                           confidence: Double): Trend {
        val needed = when {
            // Oposto forte não fica preso na histerese segurando a
            // direção antiga enquanto o gráfico já virou (30/12).
            abs(score) >= 0.65 -> 2
            regime == MarketRegime.LATERAL || regime == MarketRegime.VOLATIL -> confirmFrames + 2
            confidence < 0.40 -> confirmFrames + 1
            abs(score) >= 0.62 && confidence >= 0.68 -> 2
            else -> confirmFrames
        }
        return nextInternal(raw, score, needed)
    }

    @Synchronized fun next(raw: Trend, score: Double): Trend =
        nextInternal(raw, score, confirmFrames)

    private fun nextInternal(raw: Trend, score: Double, confirm: Int): Trend {
        if (raw == Trend.INSUFICIENTE) return shown.takeIf { it != Trend.INSUFICIENTE } ?: raw
        // Dividido: pontuação fraca não sustenta Alta/Baixa.
        val effective = if ((raw == Trend.ALTA || raw == Trend.BAIXA) && abs(score) < 0.18) Trend.LATERAL else raw
        if (shown == Trend.INSUFICIENTE || effective == shown) {
            shown = effective; pending = null; pendingCount = 0; return shown
        }
        val opposite = (shown == Trend.ALTA && effective == Trend.BAIXA) ||
            (shown == Trend.BAIXA && effective == Trend.ALTA)
        val needed = if (opposite) confirm else maxOf(2, confirm - 1)
        if (pending == effective) pendingCount++ else { pending = effective; pendingCount = 1 }
        if (pendingCount >= needed) { shown = effective; pending = null; pendingCount = 0 }
        return shown
    }
}

/**
 * Movimento atual descritivo a partir dos candles do próprio quadro.
 * Comparar o preço normalizado entre quadros engana: a região detectada
 * é a caixa dos candles coloridos e muda quando o gráfico rola/reescala,
 * então o preço caindo podia parecer subindo (bug foto 30/12 15:30).
 * Dentro de um quadro a normalização é a mesma para todos os candles,
 * logo o deslocamento recente dos fechamentos tem o sinal real.
 */
object MovementDirection {
    fun fromCandles(candles: List<Candle>): CandleDirection? {
        val ordered = candles.sortedBy { it.centerX }
        if (ordered.size < 4) return null
        val recent = ordered.takeLast(minOf(6, ordered.size))
        // 1.62: limiar pela faixa RECENTE, não pela faixa inteira da
        // tela. Com histórico grande e candle pequeno (fotos 30/12
        // 17:47), 6% da faixa total nunca era atingido e ficava
        // "SEM MOVIMENTO" com o preço se mexendo. Piso absoluto de
        // 0,4% da altura normalizada evita jitter de detecção quando
        // está realmente parado.
        val recentRange = (recent.maxOf { it.high } - recent.minOf { it.low })
            .coerceAtLeast(0.001)
        val displacement = recent.last().close - recent.first().close
        val slope = AnalysisEngine.linearSlope(recent.map { it.close }) * (recent.size - 1)
        val move = 0.6 * displacement + 0.4 * slope
        // Passo do candle em formação vs fechamento anterior: tick
        // claro já mostra a direção, mesmo com a janela mista.
        val lastStep = recent.last().close - recent[recent.size - 2].close
        val threshold = maxOf(0.004, 0.15 * recentRange)
        return when {
            move >= threshold || lastStep >= 0.008 -> CandleDirection.ALTA
            move <= -threshold || lastStep <= -0.008 -> CandleDirection.BAIXA
            else -> CandleDirection.NEUTRO
        }
    }
}

/**
 * 1.63: movimento atual = preço AGORA, leitura separada da tendência
 * geral. Não recebe tendência/score/janela de candles: só o tick da
 * linha de preço (Y absoluto da tela; Y menor = preço maior = ALTA,
 * Y maior = preço menor = BAIXA). Antes o movimento vinha de
 * MovementDirection.fromCandles (janela de 6 candles, leitura tipo
 * tendência) com prioridade sobre o tick e renovando o timeout a
 * cada quadro: foto 30/12 18:09, preço subindo e "DESCENDO" travado.
 * O timestamp só renova em evento real de direção, então parado
 * vira NEUTRO no timeout e inversão de 2px troca na hora.
 */
class MovementTracker {
    var direction: CandleDirection? = null
        private set
    private var referenceY: Int? = null
    private var lastEventAt = 0L

    fun onPriceY(y: Int, now: Long): CandleDirection? {
        val reference = referenceY
        if (reference == null) {
            referenceY = y
            return current(now)
        }
        val deltaY = y - reference
        when {
            // Salto grande = reescala/rolagem do gráfico, não é tick:
            // só recentra, sem inventar direção nem renovar timeout.
            abs(deltaY) > 40 -> referenceY = y
            abs(deltaY) >= 2 -> {
                direction = if (deltaY < 0) CandleDirection.ALTA
                    else CandleDirection.BAIXA
                referenceY = y
                lastEventAt = now
            }
        }
        return current(now)
    }

    /** Sem linha de preço no quadro: passo do candle em formação. */
    fun onCandleStep(step: Double, now: Long): CandleDirection? {
        when {
            step >= 0.004 -> {
                direction = CandleDirection.ALTA; lastEventAt = now
            }
            step <= -0.004 -> {
                direction = CandleDirection.BAIXA; lastEventAt = now
            }
        }
        return current(now)
    }

    fun current(now: Long): CandleDirection? {
        if (lastEventAt > 0L && now - lastEventAt >= 1_800L) {
            direction = CandleDirection.NEUTRO
            lastEventAt = 0L
            referenceY = null
        }
        return direction
    }
}
