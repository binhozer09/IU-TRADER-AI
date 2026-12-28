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
    data class Backtest(val trades: Int, val wins: Int, val losses: Int, val winRate: Double, val note: String, val expiry: Int = 1)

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


    fun timeframeDurationMs(timeframe: String): Long = when (timeframe) {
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
    private fun validCandle(c: TechnicalAnalysisEngine.Candle): Boolean {
        val values=listOf(c.open,c.high,c.low,c.close,c.body,c.upperWick,c.lowerWick)
        return values.all{it.isFinite()}&&c.high>=maxOf(c.open,c.close)&&c.low<=minOf(c.open,c.close)&&
            c.high>c.low&&c.body>=0.0&&c.upperWick>=0.0&&c.lowerWick>=0.0
    }

    @Synchronized
    fun updateRollingCandles(context: Context, visible: List<TechnicalAnalysisEngine.Candle>): List<TechnicalAnalysisEngine.Candle> {
        val clean=visible.filter(::validCandle).takeLast(200)
        if(clean.size<3)return loadRollingCandles(context)
        val prefs=context.getSharedPreferences("visual_candle_history",Context.MODE_PRIVATE)
        val tf=calibration(context).timeframe
        val interval=timeframeDurationMs(tf)
        val bucket=System.currentTimeMillis()/interval
        val medianBody=clean.map{it.body}.sorted().let{it[it.size/2]}.toFloat()
        val previousScale=prefs.getFloat("body_scale",-1f)
        val previousTf=prefs.getString("stored_timeframe",null)
        val ratio=if(previousScale>0f&&medianBody>0f)medianBody/previousScale else 1f
        val scaleChanged=previousScale>0f&&(ratio<0.40f||ratio>2.50f)
        val tfChanged=previousTf!=null&&previousTf!=tf
        if(scaleChanged||tfChanged)prefs.edit().clear().apply()
        prefs.edit().putFloat("body_scale",medianBody).putString("stored_timeframe",tf).apply()
        val stored=try{JSONArray(prefs.getString("candles","[]"))}catch(_:Exception){JSONArray()}
        val history=mutableListOf<TechnicalAnalysisEngine.Candle>()
        for(i in 0 until stored.length()){
            val obj=stored.optJSONObject(i)?:continue
            runCatching{parseCandle(obj)}.getOrNull()?.takeIf(::validCandle)?.let(history::add)
        }
        val current=clean.last()
        val pending=prefs.getString("pending_candle",null)
        val lastBucket=prefs.getLong("last_bucket",-1L)
        // Reaproveita todo o histórico visível quando a base persistida ainda é curta.
        // Sem isso, uma base antiga com 1–34 candles nunca era reconstruída e o app
        // aguardava um candle por período (até dezenas de minutos) mesmo com o gráfico cheio.
        // Se o histórico salvo estiver menor que a série já visível no gráfico,
        // reconstrói a base com candles realmente detectados na tela. Evita esperar
        // um candle por timeframe quando o app já consegue enxergar vários candles.
        val bootstrapVisibleHistory = clean.size >= 3 && history.size < clean.size - 1
        if(lastBucket<0L||history.isEmpty()||bootstrapVisibleHistory){
            history.clear();history.addAll(clean.dropLast(1).takeLast(200))
            prefs.edit().putLong("last_bucket",bucket).putString("pending_candle",candleJson(current).toString())
                .putString("candles",JSONArray().apply{history.forEach{put(candleJson(it))}}.toString()).apply()
        }else if(bucket>lastBucket){
            if(pending!=null)runCatching{parseCandle(JSONObject(pending))}.getOrNull()?.takeIf(::validCandle)?.let(history::add)
            while(history.size>500)history.removeAt(0)
            prefs.edit().putLong("last_bucket",bucket).putString("pending_candle",candleJson(current).toString())
                .putString("candles",JSONArray().apply{history.forEach{put(candleJson(it))}}.toString()).apply()
        }else prefs.edit().putString("pending_candle",candleJson(current).toString()).apply()
        return (history+current).takeLast(500)
    }

    fun loadRollingCandles(context: Context): List<TechnicalAnalysisEngine.Candle> {
        val a = try { JSONArray(context.getSharedPreferences("visual_candle_history", Context.MODE_PRIVATE)
            .getString("candles", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o -> runCatching { parseCandle(o) }.getOrNull() } }.filter(::validCandle)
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
    fun backtest(candles: List<TechnicalAnalysisEngine.Candle>, expiry: Int = 1): Backtest {
        val horizon=expiry.coerceIn(1,10)
        if(candles.size<TechnicalAnalysisEngine.BACKTEST_MIN_CANDLES+horizon)
            return Backtest(0,0,0,0.0,"Dados insuficientes: necessários ${TechnicalAnalysisEngine.BACKTEST_MIN_CANDLES+horizon} candles.",horizon)
        var wins=0;var losses=0
        for(i in (TechnicalAnalysisEngine.BACKTEST_MIN_CANDLES-1) until (candles.size-horizon)){
            val result=TechnicalAnalysisEngine.analyze(candles.subList(0,i+1))
            val entry=candles[i].close;val exit=candles[i+horizon].close
            when{
                result.signal.startsWith("CALL")&&exit>entry->wins++
                result.signal.startsWith("CALL")&&exit<entry->losses++
                result.signal.startsWith("PUT")&&exit<entry->wins++
                result.signal.startsWith("PUT")&&exit>entry->losses++
            }
        }
        val total=wins+losses
        return Backtest(total,wins,losses,if(total==0)0.0 else wins*100.0/total,
            "Walk-forward: entrada no fechamento do sinal e saída após $horizon candle(s); empates omitidos; sem payout ou lucro real.",horizon)
    }

    fun trainAdaptiveModel(context: Context): String {
        val rows=try{JSONArray(context.getSharedPreferences("signal_history",Context.MODE_PRIVATE).getString("rows","[]"))}catch(_:Exception){JSONArray()}
        val samples=mutableListOf<Pair<DoubleArray,Double>>()
        var latestLabel=0L
        for(i in 0 until rows.length()){
            val o=rows.optJSONObject(i)?:continue
            val outcome=o.optString("outcome");val signal=o.optString("signal")
            if(outcome!="ACERTO"&&outcome!="ERRO")continue
            if(!signal.startsWith("CALL")&&!signal.startsWith("PUT"))continue
            // Sinais de prévia com períodos curtos não entram no treinamento rotulado.
            if(signal.contains("PRÉVIA", ignoreCase = true))continue
            latestLabel=maxOf(latestLabel,o.optLong("labeledAt"))
            val x=doubleArrayOf(if(signal.startsWith("CALL"))1.0 else -1.0,
                ((o.optDouble("rsi",50.0)-50.0)/50.0).coerceIn(-1.0,1.0),
                when(o.optString("trend")){"Alta"->1.0;"Baixa"->-1.0;else->0.0})
            samples.add(x to if(outcome=="ACERTO")1.0 else 0.0)
        }
        val prefs=context.getSharedPreferences("adaptive_model",Context.MODE_PRIVATE)
        val fingerprint="${samples.size}:$latestLabel"
        if(samples.size<40||samples.none{it.second==1.0}||samples.none{it.second==0.0})
            return "IA experimental aguardando 40 resultados rotulados, com acertos e erros."
        if(prefs.getString("fingerprint","")==fingerprint)return modelStatus(context)
        val split=(samples.size*.8).toInt().coerceIn(1,samples.size-1)
        val train=samples.take(split);val valid=samples.drop(split)
        if(train.none{it.second==1.0}||train.none{it.second==0.0}||valid.none{it.second==1.0}||valid.none{it.second==0.0}){
            prefs.edit().putInt("samples",samples.size).putFloat("validationAccuracy",0f)
                .putBoolean("validated",false).putString("fingerprint",fingerprint).apply()
            return "IA aguardando amostra de validação com acertos e erros."
        }
        val w=doubleArrayOf(0.0,0.0,0.0,0.0)
        repeat(500){for((x,y) in train){
            val z=(w[0]+w[1]*x[0]+w[2]*x[1]+w[3]*x[2]).coerceIn(-20.0,20.0)
            val error=y-1.0/(1.0+exp(-z));w[0]+=.02*error
            for(k in 0..2)w[k+1]+=.02*error*x[k]
        }}
        val correct=valid.count{(x,y)->
            val z=(w[0]+w[1]*x[0]+w[2]*x[1]+w[3]*x[2]).coerceIn(-20.0,20.0)
            (1.0/(1.0+exp(-z))>=.5)==(y>=.5)
        }
        val accuracy=correct*100.0/valid.size
        prefs.edit().putFloat("bias",w[0].toFloat()).putFloat("directionWeight",w[1].toFloat())
            .putFloat("rsiWeight",w[2].toFloat()).putFloat("trendWeight",w[3].toFloat())
            .putFloat("validationAccuracy",accuracy.toFloat()).putInt("samples",samples.size)
            .putBoolean("validated",accuracy>=55.0).putString("fingerprint",fingerprint).apply()
        return modelStatus(context)
    }

    fun adaptiveProbability(context: Context, signal: String, rsi: Double, trend: String): Double? {
        trainAdaptiveModel(context)
        val p=context.getSharedPreferences("adaptive_model",Context.MODE_PRIVATE)
        if(!p.getBoolean("validated",false)||p.getInt("samples",0)<40)return null
        val direction=if(signal.startsWith("CALL"))1.0 else if(signal.startsWith("PUT"))-1.0 else 0.0
        val r=((rsi-50.0)/50.0).coerceIn(-1.0,1.0)
        val t=when(trend){"Alta"->1.0;"Baixa"->-1.0;else->0.0}
        val z=(p.getFloat("bias",0f)+p.getFloat("directionWeight",0f)*direction+
            p.getFloat("rsiWeight",0f)*r+p.getFloat("trendWeight",0f)*t).toDouble().coerceIn(-20.0,20.0)
        return 1.0/(1.0+exp(-z))
    }

    fun applyAdaptiveFilter(context: Context, result: TechnicalAnalysisEngine.Result): TechnicalAnalysisEngine.Result {
        if(!result.signal.startsWith("CALL")&&!result.signal.startsWith("PUT"))return result
        val probability=adaptiveProbability(context,result.signal,result.rsi,result.trend)?:return result
        return if(probability<.52)result.copy(signal="AGUARDANDO",confirmation="IA não confirmou o sinal",
            detail=result.detail+" • IA experimental: ${String.format("%.1f",probability*100)}%; aguardando.")
        else result.copy(confirmation=result.confirmation+" • IA validada",
            detail=result.detail+" • Probabilidade experimental validada: ${String.format("%.1f",probability*100)}%.")
    }

    fun modelStatus(context: Context): String {
        val p=context.getSharedPreferences("adaptive_model",Context.MODE_PRIVATE)
        val n=p.getInt("samples",0);val accuracy=p.getFloat("validationAccuracy",0f)
        return when{
            n<40->"IA experimental não treinada: $n/40 resultados rotulados."
            !p.getBoolean("validated",false)->"IA sem validação suficiente: ${String.format("%.1f",accuracy)}% (mínimo 55%)."
            else->"IA experimental ativa: $n rótulos • validação separada ${String.format("%.1f",accuracy)}%."
        }
    }

    fun labelLatest(context: Context, win: Boolean): Boolean {
        val p=context.getSharedPreferences("signal_history",Context.MODE_PRIVATE)
        val rows=try{JSONArray(p.getString("rows","[]"))}catch(_:Exception){JSONArray()}
        val now=System.currentTimeMillis()
        for(i in rows.length()-1 downTo 0){
            val row=rows.optJSONObject(i)?:continue
            if(row.optString("outcome")!="PENDENTE")continue
            val signal=row.optString("signal")
            if(!signal.startsWith("CALL")&&!signal.startsWith("PUT"))continue
            val expiryAt=row.optLong("expiresAt",row.optLong("time")+timeframeDurationMs(row.optString("timeframe","1m")))
            if(now<expiryAt)return false
            row.put("outcome",if(win)"ACERTO" else "ERRO");row.put("labeledAt",now)
            p.edit().putString("rows",rows.toString()).apply()
            trainAdaptiveModel(context)
            return true
        }
        return false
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
        val probability = adaptiveProbability(context, result.signal, result.rsi, result.trend)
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
        val bt = backtest(candles.takeLast(240), 1)
        val btText = if (bt.trades == 0) "Backtest: aguardando histórico e sinais" else
            "Backtest visual após ${bt.expiry} candle(s): ${bt.trades} sinais • ${String.format("%.1f", bt.winRate)}% acerto; sem payout"
        return result.detail + "\n" + levelText + "\n" + fibText + "\n" + advancedText + "\n" +
            fibAdvancedText + "\n" + breakoutAdvancedText + " • Período: " + tf + "\n" +
            btText + "\n" + probabilityText + "\n" + model
    }
}
