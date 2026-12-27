package com.iutraderai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp

/**
 * Research utilities operating on candles extracted from the visible chart.
 * These are heuristic OHLC estimates, not exchange-grade market data.
 */
object MarketResearchEngine {
    data class Levels(val support: Double, val resistance: Double, val nearSupport: Boolean, val nearResistance: Boolean)
    data class Backtest(val trades: Int, val wins: Int, val losses: Int, val winRate: Double, val note: String)

    data class Calibration(val left: Float, val top: Float, val right: Float, val bottom: Float, val timeframe: String)

    fun calibration(context: Context): Calibration {
        val p = context.getSharedPreferences("chart_calibration", Context.MODE_PRIVATE)
        val tf = p.getString("timeframe", "1m") ?: "1m"
        return Calibration(
            p.getFloat("left", 0.12f).coerceIn(0f, 0.45f),
            p.getFloat("top", 0.12f).coerceIn(0f, 0.45f),
            p.getFloat("right", 0.88f).coerceIn(0.55f, 1f),
            p.getFloat("bottom", 0.70f).coerceIn(0.55f, 1f),
            tf
        )
    }

    fun saveCalibration(context: Context, left: Float, top: Float, right: Float, bottom: Float, timeframe: String) {
        require(left in 0f..0.45f && top in 0f..0.45f && right in 0.55f..1f && bottom in 0.55f..1f)
        require(right > left && bottom > top)
        require(timeframe in setOf("5s", "15s", "30s", "1m", "5m", "15m", "1h", "4h"))
        context.getSharedPreferences("chart_calibration", Context.MODE_PRIVATE).edit()
            .putFloat("left", left).putFloat("top", top).putFloat("right", right).putFloat("bottom", bottom)
            .putString("timeframe", timeframe).apply()
        resetRollingCandles(context)
    }


    private fun timeframeMillis(timeframe: String): Long = when (timeframe) {
        "5s" -> 5_000L
        "15s" -> 15_000L
        "30s" -> 30_000L
        "1m" -> 60_000L
        "5m" -> 300_000L
        "15m" -> 900_000L
        "1h" -> 3_600_000L
        "4h" -> 14_400_000L
        else -> 60_000L
    }

    private fun candleJson(c: TechnicalAnalysisEngine.Candle) = JSONObject().apply {
        put("open", c.open); put("high", c.high); put("low", c.low); put("close", c.close)
        put("bullish", c.bullish); put("body", c.body)
        put("upperWick", c.upperWick); put("lowerWick", c.lowerWick)
    }

    private fun parseCandle(o: JSONObject) = TechnicalAnalysisEngine.Candle(
        o.optDouble("open"), o.optDouble("high"), o.optDouble("low"), o.optDouble("close"),
        o.optBoolean("bullish"), o.optDouble("body"), o.optDouble("upperWick"), o.optDouble("lowerWick")
    )

    /**
     * Stores a rolling visual-candle series. The current rightmost candle is sampled
     * no more often than the selected timeframe. Values remain screen-coordinate estimates.
     */
    @Synchronized
    fun updateRollingCandles(context: Context, visible: List<TechnicalAnalysisEngine.Candle>): List<TechnicalAnalysisEngine.Candle> {
        if (visible.isEmpty()) return loadRollingCandles(context)
        val prefs = context.getSharedPreferences("visual_candle_history", Context.MODE_PRIVATE)
        val interval = timeframeMillis(calibration(context).timeframe)
        val bucket = System.currentTimeMillis() / interval
        val stored = try { JSONArray(prefs.getString("candles", "[]")) } catch (_: Exception) { JSONArray() }
        val history = mutableListOf<TechnicalAnalysisEngine.Candle>()
        for (i in 0 until stored.length()) stored.optJSONObject(i)?.let { history.add(parseCandle(it)) }

        val current = visible.last()
        val pendingJson = prefs.getString("pending_candle", null)
        val lastBucket = prefs.getLong("last_bucket", -1L)

        if (lastBucket < 0L || history.isEmpty()) {
            // Seed only completed visible candles; keep the rightmost candle as the live sample.
            history.clear()
            history.addAll(visible.dropLast(1).takeLast(200))
            prefs.edit()
                .putLong("last_bucket", bucket)
                .putString("pending_candle", candleJson(current).toString())
                .putString("candles", JSONArray().apply { history.forEach { put(candleJson(it)) } }.toString())
                .apply()
        } else if (bucket > lastBucket) {
            // Close the previous interval exactly once, then begin the next interval.
            if (pendingJson != null) {
                try { history.add(parseCandle(JSONObject(pendingJson))) } catch (_: Exception) { }
            }
            while (history.size > 500) history.removeAt(0)
            prefs.edit()
                .putLong("last_bucket", bucket)
                .putString("pending_candle", candleJson(current).toString())
                .putString("candles", JSONArray().apply { history.forEach { put(candleJson(it)) } }.toString())
                .apply()
        } else {
            // Update the in-progress candle without adding duplicate historical rows.
            prefs.edit().putString("pending_candle", candleJson(current).toString()).apply()
        }
        // Inclui a vela em formação na análise; antes ela ficava de fora até o próximo período.
        return (history + current).takeLast(500)
    }

    fun loadRollingCandles(context: Context): List<TechnicalAnalysisEngine.Candle> {
        val a = try { JSONArray(context.getSharedPreferences("visual_candle_history", Context.MODE_PRIVATE)
            .getString("candles", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> parseCandle(o) } }
    }

    fun resetRollingCandles(context: Context) {
        context.getSharedPreferences("visual_candle_history", Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun levels(candles: List<TechnicalAnalysisEngine.Candle>): Levels? {
        if (candles.size < 8) return null
        val window = candles.takeLast(31)
        val current = window.last().close
        val completed = window.dropLast(1)
        val pivotLows = completed.indices.filter { i -> i in 1 until completed.lastIndex && completed[i].low <= completed[i - 1].low && completed[i].low <= completed[i + 1].low }.map { completed[it].low }
        val pivotHighs = completed.indices.filter { i -> i in 1 until completed.lastIndex && completed[i].high >= completed[i - 1].high && completed[i].high >= completed[i + 1].high }.map { completed[it].high }
        val support = pivotLows.filter { it <= current }.maxOrNull() ?: completed.minOf { it.low }
        val resistance = pivotHighs.filter { it >= current }.minOrNull() ?: completed.maxOf { it.high }
        val span = (resistance - support).coerceAtLeast(1e-9)
        return Levels(support, resistance, abs(current - support) / span <= 0.12, abs(resistance - current) / span <= 0.12)
    }

    fun applyLevelFilter(
        candles: List<TechnicalAnalysisEngine.Candle>,
        result: TechnicalAnalysisEngine.Result
    ): TechnicalAnalysisEngine.Result {
        val zone = levels(candles) ?: return result
        val blocked = (result.signal.startsWith("CALL") && zone.nearResistance) ||
            (result.signal.startsWith("PUT") && zone.nearSupport)
        if (!blocked) return result
        val reason = if (result.signal.startsWith("CALL"))
            "CALL bloqueado: preço visual próximo da resistência estimada."
        else "PUT bloqueado: preço visual próximo do suporte estimado."
        return result.copy(signal = "AGUARDANDO", confirmation = "Bloqueio por zona de preço",
            detail = result.detail + " • " + reason)
    }

    /**
     * Simple walk-forward simulation. Entry uses only information available at candle i;
     * outcome is the direction of the next candle. No payout/expiry claim is made.
     */
    fun backtest(candles: List<TechnicalAnalysisEngine.Candle>): Backtest {
        if (candles.size < TechnicalAnalysisEngine.MIN_CANDLES + 1) return Backtest(0, 0, 0, 0.0, "Dados insuficientes: envie ao menos ${TechnicalAnalysisEngine.MIN_CANDLES + 1} candles.")
        var wins = 0
        var losses = 0
        for (i in (TechnicalAnalysisEngine.MIN_CANDLES - 1) until candles.lastIndex) {
            val sample = candles.subList(0, i + 1)
            val result = TechnicalAnalysisEngine.analyze(sample)
            val next = candles[i + 1]
            if (result.signal.startsWith("CALL")) {
                if (next.close > next.open) wins++ else losses++
            } else if (result.signal.startsWith("PUT")) {
                if (next.close < next.open) wins++ else losses++
            }
        }
        val n = wins + losses
        return Backtest(n, wins, losses, if (n == 0) 0.0 else wins * 100.0 / n,
            "Simulação direcional candle seguinte; não representa payout nem lucro real.")
    }

    /**
     * Online logistic model trained only from manually labeled historical signals.
     * Requires at least 30 labeled examples and both outcomes; otherwise returns null.
     */
    fun trainAdaptiveModel(context: Context): String {
        val p = context.getSharedPreferences("signal_history", Context.MODE_PRIVATE)
        val rows = JSONArray(p.getString("rows", "[]"))
        val samples = mutableListOf<Pair<DoubleArray, Double>>()
        var latestLabelTime = 0L
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val outcome = o.optString("outcome")
            if (outcome != "ACERTO" && outcome != "ERRO") continue
            latestLabelTime = maxOf(latestLabelTime, o.optLong("labeledAt"))
            val signal = o.optString("signal")
            val features = doubleArrayOf(
                if (signal.startsWith("CALL")) 1.0 else if (signal.startsWith("PUT")) -1.0 else 0.0,
                ((o.optDouble("rsi", 50.0) - 50.0) / 50.0).coerceIn(-1.0, 1.0),
                if (o.optString("trend") == "Alta") 1.0 else if (o.optString("trend") == "Baixa") -1.0 else 0.0
            )
            samples.add(features to if (outcome == "ACERTO") 1.0 else 0.0)
        }
        val fingerprint = "${samples.size}:${latestLabelTime}"
        if (samples.size < 40 || samples.none { it.second == 1.0 } || samples.none { it.second == 0.0 })
            return "Modelo experimental aguardando 40 sinais rotulados, com acertos e erros."
        val modelPrefs = context.getSharedPreferences("adaptive_model", Context.MODE_PRIVATE)
        if (modelPrefs.getString("fingerprint", "") == fingerprint)
            return "Modelo experimental treinado com ${samples.size} rótulos; validação separada: ${modelPrefs.getFloat("validationAccuracy", 0f)}%."
        val split = (samples.size * 0.8).toInt().coerceIn(1, samples.size - 1)
        val training = samples.take(split)
        val validation = samples.drop(split)
        val weights = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        val rate = 0.03
        repeat(350) {
            for ((x, y) in training) {
                val z = (weights[0] + weights[1] * x[0] + weights[2] * x[1] + weights[3] * x[2]).coerceIn(-20.0, 20.0)
                val prediction = 1.0 / (1.0 + exp(-z))
                val error = y - prediction
                weights[0] += rate * error
                for (k in 0..2) weights[k + 1] += rate * error * x[k]
            }
        }
        val correct = validation.count { (x, y) ->
            val z = (weights[0] + weights[1] * x[0] + weights[2] * x[1] + weights[3] * x[2]).coerceIn(-20.0, 20.0)
            ((1.0 / (1.0 + exp(-z))) >= 0.5) == (y >= 0.5)
        }
        val accuracy = correct * 100.0 / validation.size
        modelPrefs.edit()
            .putFloat("bias", weights[0].toFloat())
            .putFloat("directionWeight", weights[1].toFloat())
            .putFloat("rsiWeight", weights[2].toFloat())
            .putFloat("trendWeight", weights[3].toFloat())
            .putFloat("validationAccuracy", accuracy.toFloat())
            .putInt("samples", samples.size)
            .putString("fingerprint", fingerprint)
            .apply()
        return "Modelo experimental: ${training.size} treino • ${validation.size} validação • ${String.format("%.1f", accuracy)}% acerto na amostra separada. Não gera nem confirma sinais."
    }

    fun modelStatus(context: Context): String {
        val p = context.getSharedPreferences("adaptive_model", Context.MODE_PRIVATE)
        val n = p.getInt("samples", 0)
        return if (n < 40) "Modelo experimental ainda não treinado (${n}/40 rótulos)." else
            "Modelo experimental: ${n} rótulos • validação separada: ${String.format("%.1f", p.getFloat("validationAccuracy", 0f))}% • não participa dos sinais."
    }

    fun enrich(context: Context, candles: List<TechnicalAnalysisEngine.Candle>, result: TechnicalAnalysisEngine.Result): String {
        val l = levels(candles)
        val levelText = if (l == null) "Suporte/resistência: dados insuficientes" else
            "Suporte %.1f • Resistência %.1f • %s".format(l.support, l.resistance,
                when { l.nearSupport -> "próximo do suporte"; l.nearResistance -> "próximo da resistência"; else -> "entre níveis" })
        val recent = candles.takeLast(31)
        val prior = recent.dropLast(1)
        val swingHigh = prior.maxOfOrNull { it.high } ?: 0.0
        val swingLow = prior.minOfOrNull { it.low } ?: 0.0
        val swingRange = (swingHigh - swingLow).coerceAtLeast(1e-9)
        val fib382 = swingHigh - swingRange * 0.382
        val fib618 = swingHigh - swingRange * 0.618
        val lastClose = recent.lastOrNull()?.close ?: 0.0
        val breakout = when { lastClose > swingHigh -> "Possível rompimento da máxima anterior"; lastClose < swingLow -> "Possível rompimento da mínima anterior"; else -> "Sem rompimento confirmado" }
        val fibText = "Fibonacci visual 38,2% %.1f • 61,8% %.1f • %s".format(fib382, fib618, breakout)
        val model = trainAdaptiveModel(context)
        val advancedLevels = AdvancedMarketAnalysis.levels(candles)
        val advancedFib = AdvancedMarketAnalysis.fibonacci(candles)
        val advancedBreakout = AdvancedMarketAnalysis.breakout(candles)
        val probability = AdvancedMarketAnalysis.trainAndPredict(context, result.signal, result.rsi, result.trend)
        val advancedText = if (advancedLevels == null) "Níveis avançados: aguardando histórico" else
            "Zonas por pivôs: suporte %.1f (%d toques) • resistência %.1f (%d toques)".format(
                advancedLevels.support, advancedLevels.supportTouches, advancedLevels.resistance, advancedLevels.resistanceTouches)
        val fibAdvancedText = if (advancedFib == null) "Fibonacci: aguardando histórico" else
            "Fibonacci %s: 38,2%% %.1f • 50%% %.1f • 61,8%% %.1f".format(
                advancedFib.direction, advancedFib.r382, advancedFib.r500, advancedFib.r618)
        val breakoutAdvancedText = "Rompimento: " + advancedBreakout.description
        val probabilityText = if (probability == null) "IA adaptativa: precisa de 40 sinais rotulados (acertos e erros)" else
            "IA experimental: probabilidade estimada %.1f%% • não é garantia".format(probability * 100.0)
        val p = context.getSharedPreferences("chart_calibration", Context.MODE_PRIVATE)
        val tf = p.getString("timeframe", "1m") ?: "1m"
        val bt = AdvancedMarketAnalysis.backtest(candles.takeLast(240), 1)
        val btText = if (bt.trades == 0) "Backtest: aguardando histórico e sinais" else
            "Backtest visual após 1 candle: ${bt.trades} sinais • ${String.format("%.1f", bt.rate)}% acerto; sem payout"
        return result.detail + "\n" + levelText + "\n" + fibText + "\n" + advancedText + "\n" +
            fibAdvancedText + "\n" + breakoutAdvancedText + " • Período: " + tf + "\n" +
            btText + "\n" + probabilityText + "\n" + model
    }
}
