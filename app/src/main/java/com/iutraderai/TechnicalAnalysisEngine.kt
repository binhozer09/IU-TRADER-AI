package com.iutraderai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

object TechnicalAnalysisEngine {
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
        for (i in period - 1 until values.size) {
            e = if (i == period - 1) values.take(period).average() else values[i] * k + e * (1-k)
            out[i] = e
        }
        return out
    }

    fun analyze(c: List<Candle>): Result {
        if (c.size < 26) return Result("AGUARDANDO","Em avaliação","Dados insuficientes",
            "Necessários 26 candles identificados.",50.0,0.0,0.0,0.0,false,"Indefinida", emptyList(),0)
        val closes = c.map { it.close }
        val changes = closes.zipWithNext { a,b -> b-a }.takeLast(14)
        val gain = changes.filter { it>0 }.sum()/14.0
        val loss = -changes.filter { it<0 }.sum()/14.0
        val rsi = if (loss==0.0) 100.0 else 100.0-100.0/(1+gain/loss)
        val e12=ema(closes,12); val e26=ema(closes,26)
        val macdLine=e12.last()-e26.last()
        val macdSeries=e12.zip(e26).map { it.first-it.second }.filter { it.isFinite() }
        val macdSignal=ema(macdSeries,9).lastOrNull() ?: macdLine
        val sma9=closes.takeLast(9).average(); val sma21=closes.takeLast(21).average()
        val last=c.last(); val prev=c[c.lastIndex-1]; val recent=c.takeLast(10)
        val range=recent.maxOf { it.high }-recent.minOf { it.low }
        val consolidation=range>0 && abs(recent.last().close-recent.first().open)/range<0.28
        val patterns=mutableListOf<String>()
        if(last.lowerWick>last.body*2 && last.upperWick<last.body) patterns.add("Martelo possível")
        if(last.upperWick>last.body*2 && last.lowerWick<last.body) patterns.add("Estrela cadente possível")
        if(last.bullish && !prev.bullish && last.close>prev.open && last.open<prev.close) patterns.add("Engolfo de alta possível")
        if(!last.bullish && prev.bullish && last.open>prev.close && last.close<prev.open) patterns.add("Engolfo de baixa possível")
        val reversal=when {
            rsi<30 && last.bullish && patterns.any { it.contains("Martelo") || it.contains("Engolfo de alta") } -> "Possível reversão de alta"
            rsi>70 && !last.bullish && patterns.any { it.contains("Estrela") || it.contains("Engolfo de baixa") } -> "Possível reversão de baixa"
            else -> "Sem confirmação"
        }
        val up=listOf(sma9>sma21,macdLine>macdSignal,rsi in 50.0..70.0,last.bullish).count { it }
        val down=listOf(sma9<sma21,macdLine<macdSignal,rsi in 30.0..50.0,!last.bullish).count { it }
        val score=maxOf(up,down)*25
        val signal=when {
            !consolidation && up==4 && rsi<75 && macdLine>macdSignal -> "CALL • EXPERIMENTAL"
            !consolidation && down==4 && rsi>25 && macdLine<macdSignal -> "PUT • EXPERIMENTAL"
            else -> "AGUARDANDO"
        }
        val trend=when { sma9>sma21 -> "Alta"; sma9<sma21 -> "Baixa"; else -> "Lateral" }
        val confirm=when { consolidation -> "Consolidação detectada"; score==100 -> "Indicadores alinhados"; else -> "Confluência insuficiente" }
        val detail="RSI %.1f • MACD %.5f • SMA9 %.5f • SMA21 %.5f • %s • %s • %s".format(
            rsi,macdLine,sma9,sma21,if(consolidation)"Consolidação" else "Sem consolidação",
            patterns.joinToString().ifBlank { "Sem padrão claro" },reversal)
        return Result(signal,trend,confirm,detail,rsi,macdLine,sma9,sma21,consolidation,reversal,patterns,score)
    }

    fun saveSignal(context: Context,r:Result) {
        val p=context.getSharedPreferences("signal_history",Context.MODE_PRIVATE)
        val a=try { JSONArray(p.getString("rows","[]")) } catch (_:Exception) { JSONArray() }
        val last=a.optJSONObject(a.length()-1)
        if(last?.optString("signal")==r.signal && System.currentTimeMillis()-last.optLong("time")<60000)return
        a.put(JSONObject().apply { put("time",System.currentTimeMillis());put("signal",r.signal)
            put("trend",r.trend);put("rsi",r.rsi);put("macd",r.macd);put("detail",r.detail);put("outcome","PENDENTE") })
        while(a.length()>500)a.remove(0)
        p.edit().putString("rows",a.toString()).apply()
    }
    fun labelLatest(context:Context,win:Boolean) {
        val p=context.getSharedPreferences("signal_history",Context.MODE_PRIVATE);val a=JSONArray(p.getString("rows","[]"))
        for(i in a.length()-1 downTo 0){val o=a.optJSONObject(i)?:continue
            if(o.optString("outcome")=="PENDENTE"){o.put("outcome",if(win)"ACERTO" else "ERRO");break}}
        p.edit().putString("rows",a.toString()).apply()
    }
    fun history(context:Context):String {
        val a=JSONArray(context.getSharedPreferences("signal_history",Context.MODE_PRIVATE).getString("rows","[]"))
        var w=0;var l=0
        for(i in 0 until a.length()) when(a.optJSONObject(i)?.optString("outcome")){"ACERTO"->w++;"ERRO"->l++}
        return "Histórico: ${a.length()} sinais • ${w} acertos • ${l} erros"
    }
}
