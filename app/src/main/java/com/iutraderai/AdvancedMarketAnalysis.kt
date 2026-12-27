package com.iutraderai

import android.content.Context
import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Camada complementar calculada sobre candles VISUAIS estimados.
 * Não substitui OHLC oficial e não promete rentabilidade.
 */
object AdvancedMarketAnalysis {
    data class Levels(val support: Double, val resistance: Double, val supportTouches: Int, val resistanceTouches: Int)
    data class Fib(val direction: String, val r382: Double, val r500: Double, val r618: Double)
    data class Breakout(val direction: String, val confirmed: Boolean, val level: Double, val description: String)
    data class Backtest(val trades: Int, val wins: Int, val losses: Int, val rate: Double, val expiry: Int)

    fun levels(candles: List<TechnicalAnalysisEngine.Candle>): Levels? {
        if (candles.size < 12) return null
        val w = candles.takeLast(80)
        val pivotsLow = mutableListOf<Double>()
        val pivotsHigh = mutableListOf<Double>()
        for (i in 2 until w.size - 2) {
            val c = w[i]
            if ((i-2..i+2).all { it == i || c.low <= w[it].low }) pivotsLow.add(c.low)
            if ((i-2..i+2).all { it == i || c.high >= w[it].high }) pivotsHigh.add(c.high)
        }
        val price = w.last().close
        val span = (w.maxOf { it.high } - w.minOf { it.low }).coerceAtLeast(1e-9)
        val tolerance = span * .012
        fun cluster(values: List<Double>, fallback: Double, below: Boolean): Pair<Double,Int> {
            val eligible = values.filter { if (below) it <= price else it >= price }
            if (eligible.isEmpty()) return fallback to 0
            val groups = eligible.groupBy { kotlin.math.round(it / tolerance).toLong() }
            val best = groups.values.maxByOrNull { it.size } ?: eligible
            return best.average() to best.size
        }
        val s = cluster(pivotsLow, w.minOf { it.low }, true)
        val r = cluster(pivotsHigh, w.maxOf { it.high }, false)
        return Levels(s.first, r.first, s.second, r.second)
    }

    fun fibonacci(candles: List<TechnicalAnalysisEngine.Candle>): Fib? {
        if (candles.size < 10) return null
        val w = candles.takeLast(80)
        val high = w.maxOf { it.high }; val low = w.minOf { it.low }
        val range = (high-low).coerceAtLeast(1e-9)
        val up = w.last().close >= w.first().open
        return if (up) Fib("Alta", high-range*.382, high-range*.5, high-range*.618)
        else Fib("Baixa", low+range*.382, low+range*.5, low+range*.618)
    }

    fun breakout(candles: List<TechnicalAnalysisEngine.Candle>): Breakout {
        if (candles.size < 32) return Breakout("Nenhum", false, 0.0, "Rompimento: histórico insuficiente")
        val prior = candles.takeLast(31).dropLast(1)
        val last = candles.last()
        val range = (last.high-last.low).coerceAtLeast(1e-9)
        val bodyRatio = last.body/range
        val hi = prior.maxOf { it.high }; val lo = prior.minOf { it.low }
        return when {
            last.close > hi -> Breakout("CALL", last.bullish && bodyRatio >= .55, hi,
                if (last.bullish && bodyRatio >= .55) "Rompimento de alta com corpo forte" else "Possível falso rompimento de alta")
            last.close < lo -> Breakout("PUT", !last.bullish && bodyRatio >= .55, lo,
                if (!last.bullish && bodyRatio >= .55) "Rompimento de baixa com corpo forte" else "Possível falso rompimento de baixa")
            else -> Breakout("Nenhum", false, 0.0, "Sem rompimento confirmado")
        }
    }

    fun backtest(candles: List<TechnicalAnalysisEngine.Candle>, expiry: Int = 1): Backtest {
        val horizon = expiry.coerceIn(1, 10)
        if (candles.size < TechnicalAnalysisEngine.MIN_CANDLES + horizon)
            return Backtest(0,0,0,0.0,horizon)
        var wins=0; var losses=0
        for (i in TechnicalAnalysisEngine.MIN_CANDLES-1 until candles.size-horizon) {
            val result=TechnicalAnalysisEngine.analyze(candles.subList(0,i+1))
            val entry=candles[i].close
            val exit=candles[i+horizon].close
            if (result.signal.startsWith("CALL")) { if(exit>entry) wins++ else losses++ }
            if (result.signal.startsWith("PUT")) { if(exit<entry) wins++ else losses++ }
        }
        val n=wins+losses
        return Backtest(n,wins,losses,if(n==0) 0.0 else wins*100.0/n,horizon)
    }

    fun trainAndPredict(context: Context, signal: String, rsi: Double, trend: String): Double? {
        val prefs=context.getSharedPreferences("signal_history",Context.MODE_PRIVATE)
        val rows=JSONArray(prefs.getString("rows","[]"))
        val samples=mutableListOf<Pair<DoubleArray,Double>>()
        for(i in 0 until rows.length()) {
            val o=rows.optJSONObject(i) ?: continue
            val outcome=o.optString("outcome")
            if(outcome!="ACERTO" && outcome!="ERRO") continue
            val direction=if(o.optString("signal").startsWith("CALL")) 1.0 else -1.0
            val features=doubleArrayOf(direction,((o.optDouble("rsi",50.0)-50.0)/50.0).coerceIn(-1.0,1.0),
                if(o.optString("trend")=="Alta") 1.0 else if(o.optString("trend")=="Baixa") -1.0 else 0.0)
            samples.add(features to if(outcome=="ACERTO") 1.0 else 0.0)
        }
        if(samples.size<40 || samples.none{it.second==1.0} || samples.none{it.second==0.0}) return null
        val model=context.getSharedPreferences("adaptive_model_v2",Context.MODE_PRIVATE)
        val fingerprint=samples.size.toString()+":"+rows.optJSONObject(rows.length()-1)?.optLong("labeledAt",0)
        var w=doubleArrayOf(model.getFloat("b",0f).toDouble(),model.getFloat("w1",0f).toDouble(),
            model.getFloat("w2",0f).toDouble(),model.getFloat("w3",0f).toDouble())
        if(model.getString("fingerprint","")!=fingerprint) {
            val split=(samples.size*.8).toInt().coerceIn(1,samples.size-1)
            val train=samples.take(split)
            repeat(500) {
                for((x,y) in train) {
                    val z=(w[0]+w[1]*x[0]+w[2]*x[1]+w[3]*x[2]).coerceIn(-20.0,20.0)
                    val error=y-1.0/(1.0+exp(-z))
                    w[0]+=.025*error
                    for(k in 0..2) w[k+1]+=.025*error*x[k]
                }
            }
            val valid=samples.drop(split)
            val correct = valid.count { (x, y) ->
                val score = 1.0 / (1.0 + exp(-(w[0] + w[1] * x[0] + w[2] * x[1] + w[3] * x[2]).coerceIn(-20.0, 20.0)))
                (score >= 0.5) == (y >= 0.5)
            }
            model.edit().putFloat("b",w[0].toFloat()).putFloat("w1",w[1].toFloat())
                .putFloat("w2",w[2].toFloat()).putFloat("w3",w[3].toFloat())
                .putFloat("validation",correct*100f/valid.size).putInt("samples",samples.size)
                .putString("fingerprint",fingerprint).apply()
        }
        val x0=if(signal.startsWith("CALL")) 1.0 else -1.0
        val x1=((rsi-50.0)/50.0).coerceIn(-1.0,1.0)
        val x2=if(trend=="Alta") 1.0 else if(trend=="Baixa") -1.0 else 0.0
        val z=(w[0]+w[1]*x0+w[2]*x1+w[3]*x2).coerceIn(-20.0,20.0)
        return 1.0/(1.0+exp(-z))
    }
}
