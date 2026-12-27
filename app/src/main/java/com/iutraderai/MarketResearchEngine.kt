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
        val cal = calibration(context)
        val now = System.currentTimeMillis()
        val interval = timeframeMillis(cal.timeframe)
        val stored = try { JSONArray(prefs.getString("candles", "[]")) } catch (_: Exception) { JSONArray() }
        val history = mutableListOf<TechnicalAnalysisEngine.Candle>()
        for (i in 0 until stored.length()) stored.optJSONObject(i)?.let { history.add(parseCandle(it)) }

        val last = visible.last()
        val fingerprint = listOf(last.open, last.high, last.low, last.close, if (last.bullish) 1.0 else 0.0)
            .joinToString("|") { "%.1f".format(java.util.Locale.US, it) }
        val previousFingerprint = prefs.getString("pending_fingerprint", null)
        val lastSampleAt = prefs.getLong("last_sample_at", 0L)

        if (history.isEmpty()) {
            // Initial snapshot seeds the available chart history once.
            history.addAll(visible.takeLast(200))
            prefs.edit().putLong("last_sample_at", now).putString("pending_fingerprint", fingerprint)
                .putString("candles", JSONArray().apply { history.forEach { put(candleJson(it)) } }.toString()).apply()
        } else if (fingerprint != previousFingerprint && now - lastSampleAt >= interval) {
            // Save the previously observed rightmost candle as the completed interval estimate.
            val pending = prefs.getString("pending_candle", null)
            if (pending != null) {
                try { history.add(parseCandle(JSONObject(pending))) } catch (_: Exception) { }
            } else {
                history.add(last)
            }
            while (history.size > 500) history.removeAt(0)
            prefs.edit().putLong("last_sample_at", now).putString("pending_fingerprint", fingerprint)
                .putString("pending_candle", candleJson(last).toString())
                .putString("candles", JSONArray().apply { history.forEach { put(candleJson(it)) } }.toString()).apply()
        } else if (previousFingerprint == null) {
            prefs.edit().putString("pending_fingerprint", fingerprint)
                .putString("pending_candle", candleJson(last).toString()).apply()
        } else if (fingerprint != previousFingerprint) {
            prefs.edit().putString("pending_fingerprint", fingerprint)
                .putString("pending_candle", candleJson(last).toString()).apply()
        }
        return history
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
        val window = candles.takeLast(30)
        val support = window.minOf { it.low }
        val resistance = window.maxOf { it.high }
        val last = window.last().close
        val span = (resistance - support).coerceAtLeast(1e-9)
        return Levels(support, resistance, abs(last - support) / span <= 0.12,
            abs(resistance - last) / span <= 0.12)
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
        if (candles.size < 35) return Backtest(0, 0, 0, 0.0, "Dados insuficientes: envie ao menos 35 candles.")
        var wins = 0
        var losses = 0
        for (i in 33 until candles.lastIndex) {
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
        for (i in 0 until rows.length()) {
            val o = rows.optJSONObject(i) ?: continue
            val outcome = o.optString("outcome")
            if (outcome != "ACERTO" && outcome != "ERRO") continue
            val signal = o.optString("signal")
            val x = doubleArrayOf(
                if (signal.startsWith("CALL")) 1.0 else if (signal.startsWith("PUT")) -1.0 else 0.0,
                ((o.optDouble("rsi", 50.0) - 50.0) / 50.0).coerceIn(-1.0, 1.0),
                if (o.optString("trend") == "Alta") 1.0 else if (o.optString("trend") == "Baixa") -1.0 else 0.0
            )
            samples.add(x to if (outcome == "ACERTO") 1.0 else 0.0)
        }
        if (samples.size < 30 || samples.none { it.second == 1.0 } || samples.none { it.second == 0.0 })
            return "Modelo adaptativo aguardando 30 sinais rotulados e exemplos de acerto e erro."
        val w = doubleArrayOf(0.0, 0.0, 0.0)
        val modelPrefs = context.getSharedPreferences("adaptive_model", Context.MODE_PRIVATE)
        if (modelPrefs.getInt("samples", 0) == samples.size) return "Modelo adaptativo já treinado com ${samples.size} sinais rotulados."
        val rate = 0.05
        repeat(500) {
            for ((x, y) in samples) {
                val z = (w[0] + w[1] * x[1] + w[2] * x[2] + 0.2 * x[0]).coerceIn(-20.0, 20.0)
                val prediction = 1.0 / (1.0 + exp(-z))
                val error = y - prediction
                w[0] += rate * error
                w[1] += rate * error * x[1]
                w[2] += rate * error * x[2]
            }
        }
        context.getSharedPreferences("adaptive_model", Context.MODE_PRIVATE).edit()
            .putFloat("bias", w[0].toFloat()).putFloat("rsiWeight", w[1].toFloat())
            .putFloat("trendWeight", w[2].toFloat()).putInt("samples", samples.size).apply()
        return "Modelo adaptativo treinado com ${samples.size} sinais rotulados; valide em dados separados."
    }

    fun modelStatus(context: Context): String {
        val p = context.getSharedPreferences("adaptive_model", Context.MODE_PRIVATE)
        val n = p.getInt("samples", 0)
        return if (n < 30) "Modelo ainda não treinado (${n}/30 amostras rotuladas)." else "Modelo adaptativo: ${n} amostras; requer validação fora da amostra."
    }

    fun enrich(context: Context, candles: List<TechnicalAnalysisEngine.Candle>, result: TechnicalAnalysisEngine.Result): String {
        val l = levels(candles)
        val levelText = if (l == null) "Suporte/resistência: dados insuficientes" else
            "Suporte %.1f • Resistência %.1f • %s".format(l.support, l.resistance,
                when { l.nearSupport -> "próximo do suporte"; l.nearResistance -> "próximo da resistência"; else -> "entre níveis" })
        val model = trainAdaptiveModel(context)
        val p = context.getSharedPreferences("chart_calibration", Context.MODE_PRIVATE)
        val tf = p.getString("timeframe", "1m") ?: "1m"
        val bt = if (candles.size >= 35) backtest(candles.takeLast(120)) else null
        val btText = if (bt == null) "Backtest: aguardando 35 candles" else
            "Backtest direcional: ${bt.trades} sinais • ${String.format("%.1f", bt.winRate)}% acerto (amostra visual)"
        return result.detail + "\\n" + levelText + " • Período: " + tf + "\\n" + btText + "\\n" + model
    }
}
