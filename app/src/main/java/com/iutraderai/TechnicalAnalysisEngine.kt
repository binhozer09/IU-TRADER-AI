package com.iutraderai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

object TechnicalAnalysisEngine {
    const val MIN_CANDLES = 5
    const val BACKTEST_MIN_CANDLES = 35
    data class Candle(val open: Double, val high: Double, val low: Double, val close: Double,
        val bullish: Boolean, val body: Double, val upperWick: Double, val lowerWick: Double)
    data class Result(val signal: String, val trend: String, val confirmation: String,
        val detail: String, val rsi: Double, val macd: Double, val sma9: Double, val sma21: Double,
        val consolidation: Boolean, val reversal: String, val patterns: List<String>, val score: Int)

    private fun ema(values: List<Double>, period: Int): List<Double> {
        if (values.size < period) return emptyList()
        val k = 2.0 / (period + 1)
        var e = values.take(period).average()
        val out = MutableList(values.size) { Double.NaN }
        out[period - 1] = e
        for (i in period until values.size) {
            e = values[i] * k + e * (1.0 - k)
            out[i] = e
        }
        return out
    }

    // Wilder RSI: initial arithmetic mean followed by Wilder's recursive smoothing.
    private fun wilderRsi(closes: List<Double>, period: Int = 14): Double {
        if (closes.size <= period) return 50.0
        val changes = closes.zipWithNext { a, b -> b - a }
        var avgGain = changes.take(period).filter { it > 0.0 }.sum() / period
        var avgLoss = changes.take(period).filter { it < 0.0 }.sumOf { -it } / period
        for (change in changes.drop(period)) {
            avgGain = (avgGain * (period - 1) + max(change, 0.0)) / period
            avgLoss = (avgLoss * (period - 1) + max(-change, 0.0)) / period
        }
        return when {
            avgGain == 0.0 && avgLoss == 0.0 -> 50.0
            avgLoss == 0.0 -> 100.0
            else -> 100.0 - 100.0 / (1.0 + avgGain / avgLoss)
        }
    }

    private fun trueRanges(candles: List<Candle>): List<Double> = candles.mapIndexed { i, c ->
        if (i == 0) c.high - c.low else {
            val previousClose = candles[i - 1].close
            max(c.high - c.low, max(abs(c.high - previousClose), abs(c.low - previousClose)))
        }.coerceAtLeast(0.0)
    }

    fun analyze(c: List<Candle>): Result {
        if (c.size < MIN_CANDLES) return Result("AGUARDANDO", "Em avaliação", "Dados insuficientes",
            "Necessários $MIN_CANDLES candles visuais estimados para calcular RSI, MACD e linha de sinal.",
            50.0, 0.0, 0.0, 0.0, false, "Indefinida", emptyList(), 0)
        if(c.any{v->
                val values=listOf(v.open,v.high,v.low,v.close,v.body,v.upperWick,v.lowerWick)
                values.any{!it.isFinite()}||v.high<maxOf(v.open,v.close)||v.low>minOf(v.open,v.close)||
                    v.high<=v.low||v.body<0.0||v.upperWick<0.0||v.lowerWick<0.0
            }) return Result("AGUARDANDO","Em avaliação","Candles inválidos",
                "A leitura visual gerou OHLC inconsistente. Confira região, cores e zoom do gráfico.",
                50.0,0.0,0.0,0.0,false,"Indefinida",emptyList(),0)

        val closes = c.map { it.close }
        val rsiPeriod = minOf(14, closes.size - 1).coerceAtLeast(2)
        val rsi = wilderRsi(closes, rsiPeriod)
        // A análise começa com 5 candles usando períodos curtos e identificados como prévia.
        // Com 34 candles, todos os períodos retornam aos parâmetros clássicos 12/26/9.
        val fastPeriod = minOf(12, maxOf(2, (closes.size + 2) / 3))
        val slowPeriod = minOf(26, maxOf(fastPeriod + 1, closes.size - 8))
        val eFast = ema(closes, fastPeriod)
        val eSlow = ema(closes, slowPeriod)
        val macdSeries = eFast.zip(eSlow).map { it.first - it.second }.filter { it.isFinite() }
        val macdLine = macdSeries.lastOrNull() ?: 0.0
        val signalPeriod = if (macdSeries.size >= 9) 9 else maxOf(2, macdSeries.size - 1)
        val macdSignal = ema(macdSeries, signalPeriod).lastOrNull() ?: macdLine
        val shortPeriod = minOf(9, maxOf(2, closes.size / 2))
        val longPeriod = minOf(21, maxOf(shortPeriod + 1, closes.size - 1))
        val sma9 = closes.takeLast(shortPeriod).average()
        val sma21 = closes.takeLast(longPeriod).average()
        val ema9 = ema(closes, shortPeriod).lastOrNull() ?: sma9
        val ema21 = ema(closes, longPeriod).lastOrNull() ?: sma21

        val last = c.last()
        val prev = c[c.lastIndex - 1]
        val recent = c.takeLast(10)
        val ranges = trueRanges(c)
        val atr = ranges.takeLast(14).average()
        val avgRange = ranges.takeLast(30).average().coerceAtLeast(1e-9)
        val netMove = abs(recent.last().close - recent.first().open)
        val recentRange = (recent.maxOf { it.high } - recent.minOf { it.low }).coerceAtLeast(1e-9)
        val consolidation = (netMove / recentRange < 0.22) && (atr / avgRange < 0.78)

        val patterns = mutableListOf<String>()
        val candleRange = (last.high - last.low).coerceAtLeast(1e-9)
        val bodyRatio = last.body / candleRange
        if (bodyRatio <= 0.10) patterns.add("Doji possível")
        if (last.lowerWick >= last.body * 2.0 && last.upperWick <= last.body * 0.8 && bodyRatio >= 0.12)
            patterns.add("Martelo possível")
        if (last.upperWick >= last.body * 2.0 && last.lowerWick <= last.body * 0.8 && bodyRatio >= 0.12)
            patterns.add("Estrela cadente possível")
        if (last.bullish && !prev.bullish && last.open <= prev.close && last.close >= prev.open)
            patterns.add("Engolfo de alta possível")
        if (!last.bullish && prev.bullish && last.open >= prev.close && last.close <= prev.open)
            patterns.add("Engolfo de baixa possível")
        if (last.high < prev.high && last.low > prev.low)
            patterns.add("Candle interno possível")
        if (last.bullish && !prev.bullish && last.close > (prev.open + prev.close) / 2.0 &&
            last.open < prev.close)
            patterns.add("Penetração de alta possível")
        if (!last.bullish && prev.bullish && last.close < (prev.open + prev.close) / 2.0 &&
            last.open > prev.close)
            patterns.add("Nuvem negra possível")

        val bullishReversal = last.bullish && patterns.any {
            it.contains("Martelo") || it.contains("Engolfo de alta")
        }
        val bearishReversal = !last.bullish && patterns.any {
            it.contains("Estrela") || it.contains("Engolfo de baixa")
        }
        val reversal = when {
            rsi < 35.0 && bullishReversal -> "Possível reversão de alta"
            rsi > 65.0 && bearishReversal -> "Possível reversão de baixa"
            else -> "Sem confirmação"
        }

        val up = listOf(
            ema9 > ema21, sma9 > sma21, macdLine > macdSignal,
            rsi in 50.0..70.0, last.bullish
        ).count { it }
        val down = listOf(
            ema9 < ema21, sma9 < sma21, macdLine < macdSignal,
            rsi in 30.0..50.0, !last.bullish
        ).count { it }
        val score = max(up, down) * 20
        // Combina direção das médias com a inclinação recente do preço.
        // Uma única divergência entre EMA/SMA não deve transformar automaticamente
        // um movimento direcional em "Lateral".
        val slopeWindow = closes.takeLast(minOf(10, closes.size))
        val slopeMove = slopeWindow.last() - slopeWindow.first()
        val slopeScale = ranges.takeLast(minOf(10, ranges.size)).average().coerceAtLeast(1e-9)
        val upVotes = listOf(ema9 > ema21, sma9 > sma21, slopeMove > slopeScale * 0.20).count { it }
        val downVotes = listOf(ema9 < ema21, sma9 < sma21, slopeMove < -slopeScale * 0.20).count { it }
        val trend = when {
            upVotes >= 2 -> "Alta"
            downVotes >= 2 -> "Baixa"
            else -> "Lateral"
        }

        // Usa 4 de 5 confluências em qualquer tamanho de histórico analisável.
        // A direção ainda precisa de RSI e MACD coerentes e não pode estar consolidada.
        val preview = c.size < 34
        val signal = when {
            !consolidation && up >= 4 && rsi < 75.0 && macdLine > macdSignal ->
                if (preview) "CALL • PRÉVIA ADAPTATIVA" else "CALL • EXPERIMENTAL"
            !consolidation && down >= 4 && rsi > 25.0 && macdLine < macdSignal ->
                if (preview) "PUT • PRÉVIA ADAPTATIVA" else "PUT • EXPERIMENTAL"
            else -> "AGUARDANDO"
        }
        val confirm = when {
            consolidation -> "Consolidação detectada • sem entrada"
            signal.startsWith("CALL") && preview -> "CALL prévio • $score/100 • aguardando candle fechar"
            signal.startsWith("PUT") && preview -> "PUT prévio • $score/100 • aguardando candle fechar"
            signal.startsWith("CALL") || signal.startsWith("PUT") -> "Indicadores alinhados • $score/100"
            up >= 4 && rsi >= 75.0 -> "CALL bloqueado • RSI sobrecomprado"
            down >= 4 && rsi <= 25.0 -> "PUT bloqueado • RSI sobrevendido"
            up >= 4 && macdLine <= macdSignal -> "CALL aguardando confirmação do MACD"
            down >= 4 && macdLine >= macdSignal -> "PUT aguardando confirmação do MACD"
            else -> "Confluência insuficiente • $score/100"
        }
        val periodsNote = if (c.size < 34)
            "Prévia adaptativa: RSI $rsiPeriod, EMA $fastPeriod/$slowPeriod, sinal $signalPeriod; parâmetros clássicos em 34 candles"
        else "Períodos clássicos: EMA 12/26, sinal 9"
        val detail = ("RSI Wilder %.1f • MACD %.5f • SMA9 %.5f • SMA21 %.5f • " +
            "EMA9 %.5f • EMA21 %.5f • ATR visual %.5f • %s • %s • %s • %s").format(
            rsi, macdLine, sma9, sma21, ema9, ema21, atr,
            if (consolidation) "Consolidação" else "Sem consolidação",
            patterns.joinToString().ifBlank { "Sem padrão claro" }, reversal, periodsNote
        )
        return Result(signal, trend, confirm, detail, rsi, macdLine, sma9, sma21,
            consolidation, reversal, patterns, score)
    }

    fun saveSignal(context: Context, r: Result) {
        if (!r.signal.startsWith("CALL") && !r.signal.startsWith("PUT")) return
        val p = context.getSharedPreferences("signal_history", Context.MODE_PRIVATE)
        val a = try { JSONArray(p.getString("rows", "[]")) } catch (_: Exception) { JSONArray() }
        val now = System.currentTimeMillis()
        val last = a.optJSONObject(a.length() - 1)
        val tf = MarketResearchEngine.calibration(context).timeframe
        val dedupeMs = when (tf) { "5s" -> 5_000L; "15s" -> 15_000L; "30s" -> 30_000L; "1m" -> 60_000L; "5m" -> 300_000L; "15m" -> 900_000L; "1h" -> 3_600_000L; "4h" -> 14_400_000L; else -> 60_000L }
        if (last?.optString("signal") == r.signal && last.optString("timeframe") == tf && now - last.optLong("time") < dedupeMs) return
        a.put(JSONObject().apply {
            put("time", now); put("expiresAt", now + MarketResearchEngine.timeframeDurationMs(tf));
            put("signal", r.signal); put("trend", r.trend); put("rsi", r.rsi)
            put("macd", r.macd); put("sma9", r.sma9); put("sma21", r.sma21)
            put("score", r.score); put("timeframe", tf); put("detail", r.detail); put("outcome", "PENDENTE")
        })
        while (a.length() > 500) a.remove(0)
        p.edit().putString("rows", a.toString()).apply()
    }

    fun labelLatest(context: Context, win: Boolean): Boolean = MarketResearchEngine.labelLatest(context, win)

    fun history(context: Context): String {
        val a = JSONArray(context.getSharedPreferences("signal_history", Context.MODE_PRIVATE)
            .getString("rows", "[]"))
        var wins = 0
        var losses = 0
        var pending = 0
        val recent = mutableListOf<String>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            when (o.optString("outcome")) {
                "ACERTO" -> wins++
                "ERRO" -> losses++
                "PENDENTE" -> pending++
            }
            if (i >= a.length() - 5)
                recent.add("${o.optString("signal")} • ${o.optString("outcome")} • ${o.optString("timeframe", "?")}")
        }
        val total = wins + losses
        val rate = if (total == 0) "—" else "${String.format("%.1f", wins * 100.0 / total)}%"
        return "Histórico: ${a.length()} sinais direcionais • $wins acertos • $losses erros • $pending pendentes\n" +
            "Taxa rotulada: $rate" +
            if (recent.isEmpty()) "\nNenhum sinal direcional registrado."
            else "\nRecentes:\n" + recent.asReversed().joinToString("\n")
    }
}
