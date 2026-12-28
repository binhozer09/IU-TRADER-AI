package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.abs

/** Candles visuais estimados em coordenadas normalizadas; nunca são cotações oficiais. */
// Segmentação conservadora: limita a largura dos corpos para separar candles adjacentes.
object MarketFrameAnalyzer {
    // Classificação por matiz/saturação: tolera tons claros/escuros e paletas
    // verdes, vermelhas, ciano, azuis, laranja e magenta sem depender de RGB exato.
    // Cores pouco saturadas (fundo, grade e textos brancos/cinzas) são descartadas.
    private fun candleColor(r: Int, g: Int, b: Int): Int {
        val hi = maxOf(r, g, b)
        val lo = minOf(r, g, b)
        val delta = hi - lo
        if (hi < 55 || delta < 24) return 0
        val saturation = delta.toFloat() / hi.coerceAtLeast(1)
        if (saturation < 0.20f) return 0
        val hue = when (hi) {
            r -> 60f * (((g - b).toFloat() / delta).let { if (it < 0f) it + 6f else it })
            g -> 60f * ((b - r).toFloat() / delta + 2f)
            else -> 60f * ((r - g).toFloat() / delta + 4f)
        }
        val h = ((hue % 360f) + 360f) % 360f
        return when {
            h in 42f..190f -> 1       // verde, amarelo-esverdeado e ciano
            h in 190f..265f -> 1      // azul/ciano
            h < 42f || h >= 325f -> -1 // vermelho, laranja e magenta
            else -> 0
        }
    }

    private fun pixelOffset(buffer: ByteBuffer, base: Int, rowStride: Int, pixelStride: Int, x: Int, y: Int): Int? {
        if (x < 0 || y < 0 || rowStride <= 0 || pixelStride < 4) return null
        val offset = base.toLong() + y.toLong() * rowStride.toLong() + x.toLong() * pixelStride.toLong()
        if (offset < base.toLong() || offset + 2L >= buffer.limit().toLong()) return null
        return offset.toInt()
    }

    data class FrameInfo(val width:Int,val height:Int,val sampledPixels:Int,val averageLuma:Int,
        val signal:String,val trend:String,val confirmation:String,val detail:String)

    // Tendência provisória usa apenas a inclinação dos candles visíveis; não libera CALL/PUT.
    private fun previewTrend(candles: List<TechnicalAnalysisEngine.Candle>): String {
        if (candles.size < 3) return "Em avaliação"
        val recent = candles.takeLast(8)
        val netMove = recent.last().close - recent.first().open
        val averageRange = recent.map { it.high - it.low }.average().coerceAtLeast(1e-9)
        val bullish = recent.count { it.bullish }
        val bearish = recent.size - bullish
        return when {
            netMove > averageRange * 0.20 && bullish >= bearish -> "Alta (prévia)"
            netMove < -averageRange * 0.20 && bearish >= bullish -> "Baixa (prévia)"
            else -> "Lateral (prévia)"
        }
    }


    /**
     * Divide blocos largos somente em vales reais da densidade de pixels.
     * Blocos largos e uniformes (grade, faixa ou fundo) são rejeitados.
     */
    internal fun splitColumnRunForCandles(
        density: IntArray, from: Int, until: Int, maxWidth: Int, threshold: Int
    ): List<IntRange> {
        if (from >= until) return emptyList()
        val result = mutableListOf<IntRange>()
        fun split(start: Int, end: Int, depth: Int) {
            val width = end - start
            if (width <= maxWidth) {
                if (width >= 1) result.add(start until end)
                return
            }
            if (depth >= 32 || width < 5) return
            val prefix = IntArray(width)
            val suffix = IntArray(width)
            for (i in 0 until width) {
                prefix[i] = max(if (i == 0) 0 else prefix[i - 1], density[start + i])
            }
            for (i in width - 1 downTo 0) {
                suffix[i] = max(if (i == width - 1) 0 else suffix[i + 1], density[start + i])
            }
            var valley = -1
            var valleyValue = Int.MAX_VALUE
            for (i in 2 until width - 2) {
                val leftPeak = prefix[i - 1]
                val rightPeak = suffix[i + 1]
                val smallerPeak = minOf(leftPeak, rightPeak)
                val value = density[start + i]
                val allowed = max(threshold * 2, (smallerPeak * 0.55f).toInt())
                if (smallerPeak > 0 && value <= allowed && value < valleyValue) {
                    valley = start + i
                    valleyValue = value
                }
            }
            if (valley < 0) return
            split(start, valley, depth + 1)
            split(valley + 1, end, depth + 1)
        }
        split(from, until, 0)
        return result
    }

    /** Localiza a área colorida do gráfico no quadro real; não gera candles artificiais. */
    fun autoCalibrate(image: Image, context: android.content.Context): String {
        val plane = image.planes.firstOrNull() ?: return "Calibragem: quadro sem pixels."
        val buffer = plane.buffer
        val base = 0 // Índices absolutos do plano começam no primeiro byte, independentemente da posição do cursor.
        val ps = plane.pixelStride
        val rs = plane.rowStride
        val crop = image.cropRect
        if (ps < 4 || rs <= 0 || crop.width() < 200 || crop.height() < 160)
            return "Calibragem: resolução insuficiente."
        val step = max(2, minOf(crop.width(), crop.height()) / 360)
        val cols = IntArray(crop.width())
        val rows = IntArray(crop.height())
        var y = crop.top
        while (y < crop.bottom) {
            var x = crop.left
            while (x < crop.right) {
                val idx = pixelOffset(buffer, base, rs, ps, x, y)
                if (idx != null) {
                    val r = buffer.get(idx).toInt() and 255
                    val g = buffer.get(idx + 1).toInt() and 255
                    val b = buffer.get(idx + 2).toInt() and 255
                    if (candleColor(r, g, b) != 0) { cols[x - crop.left]++; rows[y - crop.top]++ }
                }
                x += step
            }
            y += step
        }
        val sampledRows = (crop.height() + step - 1) / step
        val sampledCols = (crop.width() + step - 1) / step
        val activeX = cols.indices.filter { cols[it] >= max(2, sampledRows / 180) }
        val activeY = rows.indices.filter { rows[it] >= max(2, sampledCols / 180) }
        if (activeX.size < crop.width() * 0.28 || activeY.size < crop.height() * 0.12)
            return "Calibragem automática não encontrou o gráfico. Deixe o gráfico aberto e tente novamente."
        val leftPx = activeX[(activeX.size * 0.03).toInt()].coerceAtLeast((crop.width() * 0.03).toInt())
        val rightPx = activeX[(activeX.size * 0.97).toInt().coerceAtMost(activeX.lastIndex)].coerceAtMost((crop.width() * 0.97).toInt())
        val topPx = activeY[(activeY.size * 0.03).toInt()].coerceAtLeast((crop.height() * 0.04).toInt())
        val bottomPx = activeY[(activeY.size * 0.97).toInt().coerceAtMost(activeY.lastIndex)].coerceAtMost((crop.height() * 0.94).toInt())
        val left = (leftPx.toFloat() / crop.width()).coerceIn(0.01f, 0.44f)
        val right = (rightPx.toFloat() / crop.width()).coerceIn(0.56f, 0.99f)
        val top = (topPx.toFloat() / crop.height()).coerceIn(0.02f, 0.44f)
        val bottom = (bottomPx.toFloat() / crop.height()).coerceIn(0.56f, 0.96f)
        if (right <= left || bottom <= top) return "Calibragem automática não conseguiu delimitar a região."
        val previous = MarketResearchEngine.calibration(context)
        MarketResearchEngine.saveCalibration(context, left, top, right, bottom, previous.timeframe)
        return "Calibragem automática concluída. Região detectada: " + leftPx + ".." + rightPx + " × " + topPx + ".." + bottomPx + " px."
    }

    fun inspect(image:Image, context:android.content.Context):FrameInfo? {
        val plane=image.planes.firstOrNull() ?: return null
        val buffer:ByteBuffer=plane.buffer
        val baseOffset=0 // get(index) usa coordenadas absolutas do plano.
        val ps=plane.pixelStride
        val rs=plane.rowStride
        if(ps<4 || rs < image.width * ps || image.width<=0 || image.height<=0) return FrameInfo(
            image.width,image.height,0,0,"AGUARDANDO","Em avaliação","Quadro incompatível",
            "O formato do buffer recebido não corresponde ao quadro RGBA esperado. Reinicie a captura de tela.")
        val crop=image.cropRect
        if(crop.left<0 || crop.top<0 || crop.right>image.width || crop.bottom>image.height ||
            crop.width()<=0 || crop.height()<=0) return FrameInfo(image.width,image.height,0,0,
            "AGUARDANDO","Em avaliação","Área de captura inválida","O recorte recebido está fora dos limites do quadro. Faça a calibragem automática novamente.")
        val calibration=MarketResearchEngine.calibration(context)
        // A calibração passa a ser uma referência, não uma janela rígida:
        // expande automaticamente a busca para recuperar candles cortados nas margens.
        val left = (calibration.left * 0.5f).coerceAtLeast(0.01f)
        val right = (1f - (1f - calibration.right) * 0.5f).coerceAtMost(0.99f)
        val topMargin = (calibration.top * 0.5f).coerceAtLeast(0.02f)
        val bottomMargin = (calibration.bottom + (1f - calibration.bottom) * 0.5f).coerceAtMost(0.96f)
        val x0=(crop.left+crop.width()*left).toInt().coerceIn(crop.left,crop.right-1)
        val x1=(crop.left+crop.width()*right).toInt().coerceIn(x0+1,crop.right)
        val y0=(crop.top+crop.height()*topMargin).toInt().coerceIn(crop.top,crop.bottom-1)
        val y1=(crop.top+crop.height()*bottomMargin).toInt().coerceIn(y0+1,crop.bottom)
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
                val idx=pixelOffset(buffer,baseOffset,rs,ps,x,y)
                if(idx!=null){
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
        val threshold=max(1,(rh/stepY)/180)
        val active=BooleanArray(rw){green[it]+red[it]>=threshold}
        val candles=mutableListOf<TechnicalAnalysisEngine.Candle>()
        val density=IntArray(rw){green[it]+red[it]}
        // Barras/candles ocupam uma fração pequena da largura do gráfico.
        // O limite anterior (10% da área) agrupava várias velas em um único bloco
        // e fazia 951 colunas coloridas virarem apenas 2–3 candles.
        val maxWidth=max(8, minOf(18, rw/55))
        val segments=mutableListOf<IntRange>()
        var col=0
        while(col<rw){
            if(!active[col]){col++;continue}
            val from=col
            while(col<rw&&active[col])col++
            segments.addAll(splitColumnRunForCandles(density,from,col,maxWidth,threshold))
        }
        var rejectedSegments = 0
        for(segment in segments){
            val from=segment.first
            val end=segment.last+1
            val width=end-from
            // Ignora ruído de 1 pixel e blocos ainda largos demais para representar
            // uma vela individual; não os transforma artificialmente em OHLC.
            if(width < 2 || width > maxWidth) { rejectedSegments++; continue }
            var gc=0;var rc=0;var hi=y1;var lo=y0
            for(cx in from until end){
                gc+=green[cx];rc+=red[cx];hi=minOf(hi,top[cx]);lo=maxOf(lo,bottom[cx])
            }
            if(gc+rc<threshold*2 || lo<=hi) { rejectedSegments++; continue }
            val rows=IntArray(rh)
            for(cx in from until end){
                var cy=y0
                while(cy<y1){
                    val idx=pixelOffset(buffer,baseOffset,rs,ps,x0+cx,cy)
                    if(idx!=null){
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
        if(candles.size<3)return FrameInfo(image.width,image.height,samples,(lum/samples).toInt(),
            "AGUARDANDO","Em avaliação","Leitura insuficiente",
            "Leitura visual: ${candles.size} candles válidos; são necessários pelo menos 3 para estimar a tendência provisória. ${active.count { it }} colunas coloridas, ${segments.size} segmentos candidatos, ${rejectedSegments} rejeitados (largura máxima ${maxWidth}px) em área ${rw}×${rh}.")
        // Mesmo com apenas 3 ou 4 candles, alimenta o histórico e publica uma
        // tendência provisória. O sinal continua bloqueado até haver 5 candles válidos.
        val rolling=MarketResearchEngine.updateRollingCandles(context,candles)
        if(rolling.size<TechnicalAnalysisEngine.MIN_CANDLES)return FrameInfo(image.width,image.height,
            samples,(lum/samples).toInt(),"AGUARDANDO",previewTrend(rolling),
            "Aquecimento do histórico: ${rolling.size}/${TechnicalAnalysisEngine.MIN_CANDLES}",
            "Tendência provisória calculada com ${rolling.size} candles. Indicadores e confirmação aguardam pelo menos ${TechnicalAnalysisEngine.MIN_CANDLES} candles válidos; sinal permanece bloqueado para evitar entrada sem dados suficientes. Leitura visual: ${candles.size} candles válidos de ${segments.size} segmentos candidatos; ${active.count { it }} colunas coloridas, ${rejectedSegments} segmentos rejeitados (limite ${maxWidth}px) em área ${rw}×${rh}.")
        val base=TechnicalAnalysisEngine.analyze(rolling.takeLast(200))
        val levels=MarketResearchEngine.applyLevelFilter(rolling,base)
        val final=MarketResearchEngine.applyAdaptiveFilter(context,levels)
        TechnicalAnalysisEngine.saveSignal(context,final)
        val detail = MarketResearchEngine.enrich(context,rolling,final) + "\\nLeitura visual: ${candles.size} candles válidos; ${active.count { it }} colunas coloridas em área ${rw}×${rh}."
        return FrameInfo(image.width,image.height,samples,(lum/samples).toInt(),
            final.signal,final.trend,final.confirmation,detail)
    }
}
