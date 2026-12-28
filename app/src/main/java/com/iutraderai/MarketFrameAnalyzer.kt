package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.abs

/** Candles visuais estimados em coordenadas normalizadas; nunca são cotações oficiais. */
object MarketFrameAnalyzer {
    // Reconhece paletas comuns de candles (verde/vermelho, azul/ciano e laranja).
    // Retorna 1 para alta, -1 para baixa e 0 para pixels sem cor de candle.
    private fun candleColor(r: Int, g: Int, b: Int): Int {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        if (max - min < 28 || max < 65) return 0
        return when {
            g - r >= 20 && g >= b * 0.88 -> 1
            b - r >= 24 && b >= g * 0.92 -> 1
            r - g >= 20 && r >= b * 0.92 -> -1
            r - b >= 28 && g - b >= 18 -> -1
            else -> 0
        }
    }

    data class FrameInfo(val width:Int,val height:Int,val sampledPixels:Int,val averageLuma:Int,
        val signal:String,val trend:String,val confirmation:String,val detail:String)

    // Tendência provisória usa apenas a inclinação dos candles visíveis; não libera CALL/PUT.
    private fun previewTrend(candles: List<TechnicalAnalysisEngine.Candle>): String {
        if(candles.size < 5) return "Em avaliação"
        val closes = candles.takeLast(10).map { it.close }
        val split = (closes.size / 2).coerceAtLeast(2)
        val earlier = closes.take(split).average()
        val later = closes.drop(split).average()
        val scale = candles.takeLast(10).map { it.high - it.low }.average().coerceAtLeast(1e-9)
        val delta = later - earlier
        return when {
            delta > scale * 0.06 -> "Alta (prévia)"
            delta < -scale * 0.06 -> "Baixa (prévia)"
            else -> "Lateral (prévia)"
        }
    }

    fun inspect(image:Image, context:android.content.Context):FrameInfo? {
        val plane=image.planes.firstOrNull() ?: return null
        val buffer:ByteBuffer=plane.buffer
        val baseOffset=buffer.position()
        val ps=plane.pixelStride
        val rs=plane.rowStride
        if(ps<4 || rs<=0 || image.width<=0 || image.height<=0) return null
        val crop=image.cropRect
        val calibration=MarketResearchEngine.calibration(context)
        val x0=(crop.left+crop.width()*calibration.left).toInt().coerceIn(crop.left,crop.right-1)
        val x1=(crop.left+crop.width()*calibration.right).toInt().coerceIn(x0+1,crop.right)
        val y0=(crop.top+crop.height()*calibration.top).toInt().coerceIn(crop.top,crop.bottom-1)
        val y1=(crop.top+crop.height()*calibration.bottom).toInt().coerceIn(y0+1,crop.bottom)
        val rw=x1-x0; val rh=y1-y0
        if(rw<120 || rh<100) return FrameInfo(image.width,image.height,0,0,"AGUARDANDO",
            "Em avaliação","Calibragem inválida","A área calibrada ficou pequena. Ajuste as margens e salve novamente.")
        val green=IntArray(rw); val red=IntArray(rw)
        val top=IntArray(rw){y1}; val bottom=IntArray(rw){y0}
        val stepY=max(1,rh/520)
        var lum=0L; var samples=0; var y=y0
        while(y<y1){
            var x=x0
            while(x<x1){
                val idx=baseOffset+y*rs+x*ps
                if(idx>=0 && idx+2<buffer.limit()){
                    val r=buffer.get(idx).toInt() and 255
                    val g=buffer.get(idx+1).toInt() and 255
                    val b=buffer.get(idx+2).toInt() and 255
                    lum+=(.2126*r+.7152*g+.0722*b).toInt(); samples++
                    val color = candleColor(r, g, b)
                    if(color != 0){val col=x-x0;if(color > 0)green[col]++;else red[col]++
                        top[col]=minOf(top[col],y);bottom[col]=maxOf(bottom[col],y)}
                }
                x++
            }
            y+=stepY
        }
        if(samples==0)return null
        val threshold=max(2,(rh/stepY)/110)
        val active=BooleanArray(rw){green[it]+red[it]>=threshold}
        // NÃO unir colunas separadas por 1 pixel: em gráficos reais esse espaço costuma
        // ser justamente a separação entre candles. Unir esses espaços agrupava vários
        // candles em um único bloco largo, que depois era descartado por maxWidth.
        val candles=mutableListOf<TechnicalAnalysisEngine.Candle>()
        var col=0
        val maxWidth=max(12,rw/18)
        while(col<rw){
            if(!active[col]){col++;continue}
            val from=col;var gc=0;var rc=0;var hi=y1;var lo=y0
            while(col<rw&&active[col]){
                gc+=green[col];rc+=red[col];hi=minOf(hi,top[col]);lo=maxOf(lo,bottom[col]);col++
            }
            val width=col-from
            if(width !in 1..maxWidth || gc+rc<threshold*2 || lo<=hi)continue
            val rows=IntArray(rh)
            for(cx in from until col){
                var cy=y0
                while(cy<y1){
                    val idx=baseOffset+cy*rs+(x0+cx)*ps
                    if(idx>=0&&idx+2<buffer.limit()){
                        val r=buffer.get(idx).toInt() and 255
                        val g=buffer.get(idx+1).toInt() and 255
                        val b=buffer.get(idx+2).toInt() and 255
                        if(candleColor(r,g,b) != 0) rows[cy-y0]++
                    }
                    cy+=stepY
                }
            }
            val bodyThreshold=max(1,(width*.45).toInt())
            var bodyTop=y1;var bodyBottom=y0
            for(i in rows.indices)if(rows[i]>=bodyThreshold){bodyTop=minOf(bodyTop,y0+i);bodyBottom=maxOf(bodyBottom,y0+i)}
            if(bodyBottom<=bodyTop){bodyTop=hi;bodyBottom=lo}
            val bullish=gc>=rc
            val unit=10_000.0/rh
            fun priceAt(py:Int)=(y1-py)*unit
            val open=if(bullish)priceAt(bodyBottom)else priceAt(bodyTop)
            val close=if(bullish)priceAt(bodyTop)else priceAt(bodyBottom)
            val high=priceAt(hi);val low=priceAt(lo)
            val body=abs(close-open)
            val upper=(high-priceAt(bodyTop)).coerceAtLeast(0.0)
            val lower=(priceAt(bodyBottom)-low).coerceAtLeast(0.0)
            if(high>=maxOf(open,close)&&low<=minOf(open,close)&&body>0.0)
                candles.add(TechnicalAnalysisEngine.Candle(open,high,low,close,bullish,body,upper,lower))
        }
        if(candles.size<5)return FrameInfo(image.width,image.height,samples,(lum/samples).toInt(),
            "AGUARDANDO","Em avaliação","Leitura insuficiente",
            "Somente ${candles.size} candles identificados. Confira região, zoom e cores do gráfico.")
        val rolling=MarketResearchEngine.updateRollingCandles(context,candles)
        if(rolling.size<TechnicalAnalysisEngine.MIN_CANDLES)return FrameInfo(image.width,image.height,
            samples,(lum/samples).toInt(),"AGUARDANDO",previewTrend(rolling),
            "Aquecimento do histórico: ${rolling.size}/${TechnicalAnalysisEngine.MIN_CANDLES}",
            "Tendência provisória calculada com candles visíveis. Indicadores completos aguardam ${TechnicalAnalysisEngine.MIN_CANDLES} candles; sinal operacional permanece bloqueado.")
        val base=TechnicalAnalysisEngine.analyze(rolling.takeLast(200))
        val levels=MarketResearchEngine.applyLevelFilter(rolling,base)
        val final=MarketResearchEngine.applyAdaptiveFilter(context,levels)
        TechnicalAnalysisEngine.saveSignal(context,final)
        // A nuvem recebe apenas indicadores resumidos em segundo plano; o sinal local não espera a rede.
        CloudAssistEngine.request(context, rolling, final)
        val cloudStatus = CloudAssistEngine.status(context)
        val detail = MarketResearchEngine.enrich(context,rolling,final) + "\\n" + cloudStatus
        return FrameInfo(image.width,image.height,samples,(lum/samples).toInt(),
            final.signal,final.trend,final.confirmation,detail)
    }
}
