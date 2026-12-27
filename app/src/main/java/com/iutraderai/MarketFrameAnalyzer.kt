package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max

object MarketFrameAnalyzer {
    data class FrameInfo(val width:Int,val height:Int,val sampledPixels:Int,val averageLuma:Int,
        val signal:String,val trend:String,val confirmation:String,val detail:String)
    fun inspect(image:Image, context:android.content.Context):FrameInfo? {
        val plane=image.planes.firstOrNull()?:return null
        val buffer:ByteBuffer=plane.buffer;val ps=plane.pixelStride;val rs=plane.rowStride
        val w=image.width;val h=image.height
        if(ps<4||w<100||h<150)return null
        val calibration = MarketResearchEngine.calibration(context)
        val x0=(w*calibration.left).toInt();val x1=(w*calibration.right).toInt()
        val y0=(h*calibration.top).toInt();val y1=(h*calibration.bottom).toInt()
        val sy=max(2,h/300);val green=IntArray(x1-x0);val red=IntArray(x1-x0)
        val top=IntArray(x1-x0){h};val bottom=IntArray(x1-x0){0}
        var lum=0L;var samples=0;var y=y0
        while(y<y1){var x=x0
            while(x<x1){val idx=y*rs+x*ps
                if(idx+2<buffer.limit()){
                    val r=buffer.get(idx).toInt() and 255;val g=buffer.get(idx+1).toInt() and 255
                    val b=buffer.get(idx+2).toInt() and 255
                    lum+=(.2126*r+.7152*g+.0722*b).toInt();samples++
                    val j=x-x0
                    // Leitura de corpos em temas coloridos variados; pixels neutros do gráfico são ignorados.
                    val hi = maxOf(r, g, b)
                    val lo = minOf(r, g, b)
                    val saturated = hi - lo >= 48 && hi >= 85
                    val bullishPixel = saturated && g >= r * 1.08 && g >= b * 0.92
                    val bearishPixel = saturated && r >= g * 1.08 && r >= b * 1.02
                    if (bullishPixel) green[j]++
                    if (bearishPixel || (saturated && !bullishPixel)) red[j]++
                    if (bullishPixel || bearishPixel || (saturated && !bullishPixel)) {
                        top[j] = minOf(top[j], y)
                        bottom[j] = maxOf(bottom[j], y)
                    }
                };x++
            };y+=sy
        }
        if(samples==0)return null
        val threshold=max(2,(y1-y0)/sy/90)
        val active=BooleanArray(green.size){green[it]+red[it]>=threshold}
        val candles=mutableListOf<TechnicalAnalysisEngine.Candle>()
        var i=0
        while(i<active.size){
            if(!active[i]){i++;continue}
            val from=i;var g=0;var r=0;var hi=h;var lo=0
            while(i<active.size&&active[i]){g+=green[i];r+=red[i];hi=minOf(hi,top[i]);lo=maxOf(lo,bottom[i]);i++}
            val span=i-from
            if(span<=max(14,w/28)&&g+r>=threshold*2&&lo>hi){
                val bullish=g>=r
                // Reconta pixels por linha: o corpo tende a ocupar mais largura que os pavios.
                val rowCounts=IntArray(y1-y0)
                var cx=from
                while(cx<i){
                    var cy=y0
                    while(cy<y1){
                        val idx=cy*rs+(x0+cx)*ps
                        if(idx+2<buffer.limit()){
                            val pr=buffer.get(idx).toInt() and 255
                            val pg=buffer.get(idx+1).toInt() and 255
                            val pb=buffer.get(idx+2).toInt() and 255
                            val maxChannel = maxOf(pr, pg, pb)
                            val minChannel = minOf(pr, pg, pb)
                            if (maxChannel - minChannel >= 48 && maxChannel >= 85) rowCounts[cy-y0]++
                        }
                        cy+=sy
                    }
                    cx++
                }
                val bodyThreshold=max(1,(span*0.45).toInt())
                var bodyTop=h;var bodyBottom=0
                for(ry in rowCounts.indices) if(rowCounts[ry]>=bodyThreshold){
                    val py=y0+ry
                    bodyTop=minOf(bodyTop,py);bodyBottom=maxOf(bodyBottom,py)
                }
                if(bodyBottom<=bodyTop){bodyTop=hi;bodyBottom=lo}
                // Converte eixo Y da tela (baixo para cima) em coordenada de preço crescente.
                val open=if(bullish) (y1-bodyBottom).toDouble() else (y1-bodyTop).toDouble()
                val close=if(bullish) (y1-bodyTop).toDouble() else (y1-bodyBottom).toDouble()
                val marketHigh=(y1-hi).toDouble()
                val marketLow=(y1-lo).toDouble()
                val body=(bodyBottom-bodyTop).toDouble().coerceAtLeast(1.0)
                val upper=(bodyTop-hi).toDouble().coerceAtLeast(0.0)
                val lower=(lo-bodyBottom).toDouble().coerceAtLeast(0.0)
                candles.add(TechnicalAnalysisEngine.Candle(open,marketHigh,marketLow,close,bullish,body,upper,lower))
            }
        }
        if (candles.size < 5) return FrameInfo(w,h,samples,(lum/samples).toInt(),"AGUARDANDO","Em avaliação",
            "Leitura insuficiente","Poucos elementos coloridos identificados (${candles.size}). Ajuste a área do gráfico e o zoom.")
        val rolling = MarketResearchEngine.updateRollingCandles(context, candles)
        if (rolling.size < TechnicalAnalysisEngine.MIN_CANDLES) return FrameInfo(w,h,samples,(lum/samples).toInt(),"AGUARDANDO","Em avaliação",
            "Aquecimento do histórico","Histórico visual: ${rolling.size}/${TechnicalAnalysisEngine.MIN_CANDLES} candles estimados. Mantenha o gráfico visível; o aquecimento dos indicadores ainda não terminou.")
        val rawResult = TechnicalAnalysisEngine.analyze(rolling.takeLast(200))
        val result = MarketResearchEngine.applyLevelFilter(rolling, rawResult)
        TechnicalAnalysisEngine.saveSignal(context,result)
        val enriched = MarketResearchEngine.enrich(context, rolling, result)
        return FrameInfo(w,h,samples,(lum/samples).toInt(),result.signal,
            result.trend,result.confirmation,enriched)
    }
}
