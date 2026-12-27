package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.abs

/** Candles visuais estimados em coordenadas normalizadas; nunca são cotações oficiais. */
object MarketFrameAnalyzer {
    data class FrameInfo(val width:Int,val height:Int,val sampledPixels:Int,val averageLuma:Int,
        val signal:String,val trend:String,val confirmation:String,val detail:String)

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
                    val up=g-r>=30 && g>=r*1.12 && g>=b*1.04
                    val down=r-g>=30 && r>=g*1.12 && r>=b*1.04
                    if(up||down){val col=x-x0;if(up)green[col]++;if(down)red[col]++
                        top[col]=minOf(top[col],y);bottom[col]=maxOf(bottom[col],y)}
                }
                x++
            }
            y+=stepY
        }
        if(samples==0)return null
        val threshold=max(2,(rh/stepY)/110)
        val active=BooleanArray(rw){green[it]+red[it]>=threshold}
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
                        if((g-r>=30&&g>=r*1.12&&g>=b*1.04)||(r-g>=30&&r>=g*1.12&&r>=b*1.04))
                            rows[cy-y0]++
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
            samples,(lum/samples).toInt(),"AGUARDANDO","Em avaliação","Aquecimento do histórico",
            "Histórico visual: ${rolling.size}/${TechnicalAnalysisEngine.MIN_CANDLES} candles. Mantenha gráfico e zoom estáveis.")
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
