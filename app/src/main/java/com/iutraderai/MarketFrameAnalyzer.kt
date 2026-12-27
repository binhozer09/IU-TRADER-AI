package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Motor local de confluência visual.
 * Combina consenso direcional, força relativa dos candles, sequência recente
 * e persistência do movimento. Heurística explicável, não modelo ML treinado.
 */
object MarketFrameAnalyzer {
    data class FrameInfo(val width: Int, val height: Int, val sampledPixels: Int,
        val averageLuma: Int, val signal: String, val detail: String)
    private data class CandleColor(val x: Int, val green: Int, val red: Int) {
        val direction: Int get() = if (green >= red) 1 else -1
        val strength: Int get() = abs(green - red)
        val total: Int get() = green + red
    }

    fun inspect(image: Image): FrameInfo? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer: ByteBuffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        if (pixelStride < 4 || width < 100 || height < 150) return null
        var totalLuma = 0L
        var totalSamples = 0
        val startX = (width * 0.12f).toInt()
        val endX = (width * 0.88f).toInt()
        val startY = (height * 0.12f).toInt()
        val endY = (height * 0.70f).toInt()
        val stepY = max(2, height / 260)
        val greenByX = IntArray(endX - startX)
        val redByX = IntArray(endX - startX)
        var y = startY
        while (y < endY) {
            var x = startX
            while (x < endX) {
                val index = y * rowStride + x * pixelStride
                if (index + 2 < buffer.limit()) {
                    val r = buffer.get(index).toInt() and 0xFF
                    val g = buffer.get(index + 1).toInt() and 0xFF
                    val b = buffer.get(index + 2).toInt() and 0xFF
                    totalLuma += (0.2126 * r + 0.7152 * g + 0.0722 * b).toInt()
                    totalSamples++
                    val localX = x - startX
                    if (g > 105 && g > r * 1.22 && g > b * 1.08) greenByX[localX]++
                    if (r > 125 && r > g * 1.22 && r > b * 1.12) redByX[localX]++
                }
                x += 2
            }
            y += stepY
        }
        if (totalSamples == 0) return null
        val minBodyPixels = max(2, (endY - startY) / stepY / 90)
        val active = BooleanArray(greenByX.size) { i ->
            greenByX[i] + redByX[i] >= minBodyPixels
        }
        val candles = mutableListOf<CandleColor>()
        var i = 0
        while (i < active.size) {
            if (!active[i]) { i++; continue }
            val from = i
            var green = 0
            var red = 0
            while (i < active.size && active[i]) {
                green += greenByX[i]
                red += redByX[i]
                i++
            }
            if (i - from <= max(14, width / 28) && green + red >= minBodyPixels * 2) {
                candles.add(CandleColor(startX + (from + i) / 2, green, red))
            }
        }
        val recent = candles.takeLast(9)
        if (recent.size < 6) return FrameInfo(width, height, totalSamples,
            (totalLuma / totalSamples).toInt(), "AGUARDANDO",
            "Poucos candles reconhecidos (" + recent.size + "/6). Ajuste zoom e posição do gráfico.")

        // 1) Consenso direcional ponderado pela intensidade da cor.
        val weightedTrend = recent.sumOf { it.direction * min(it.strength, 500).toDouble() }
        val totalStrength = recent.sumOf { min(it.strength, 500).toDouble() }.coerceAtLeast(1.0)
        val trendScore = weightedTrend / totalStrength
        // 2) Impulso dos três candles mais recentes.
        val lastThree = recent.takeLast(3)
        val recentMomentum = lastThree.sumOf {
            it.direction * (it.strength.toDouble() / it.total.coerceAtLeast(1))
        } / 3.0
        // 3) Persistência: o bloco recente precisa concordar com o anterior.
        val previous = recent.dropLast(3)
        val previousBias = previous.sumOf { it.direction }.toDouble() / previous.size.coerceAtLeast(1)
        val persistence = if (trendScore * previousBias > 0) abs(previousBias) else -abs(previousBias)
        // 4) Qualidade: descarta candles com diferença de cor muito fraca.
        val strongCandles = recent.count { it.strength > it.total * 0.18 }
        val visualQuality = strongCandles.toDouble() / recent.size
        val combined = trendScore * 0.45 + recentMomentum * 0.35 + persistence * 0.20
        val confidence = (abs(combined) * visualQuality * 100).toInt().coerceIn(0, 100)
        val greenCount = recent.count { it.direction > 0 }
        val redCount = recent.size - greenCount

        val signal: String
        val detail: String
        when {
            visualQuality < 0.55 || confidence < 58 || abs(recentMomentum) < 0.35 -> {
                signal = "AGUARDANDO"
                detail = "Confluência insuficiente. Alta " + greenCount + "/9, baixa " + redCount +
                    "/9; qualidade " + (visualQuality * 100).toInt() + "%; pontuação heurística " + confidence + "/100."
            }
            combined >= 0.30 && recentMomentum > 0.40 && persistence > 0 -> {
                signal = "CALL • EXPERIMENTAL"
                detail = "Tendência, impulso e persistência alinhados para alta. Pontuação heurística " +
                    confidence + "/100. Sinal experimental; valide no gráfico."
            }
            combined <= -0.30 && recentMomentum < -0.40 && persistence > 0 -> {
                signal = "PUT • EXPERIMENTAL"
                detail = "Tendência, impulso e persistência alinhados para baixa. Pontuação heurística " +
                    confidence + "/100. Sinal experimental; valide no gráfico."
            }
            else -> {
                signal = "AGUARDANDO"
                detail = "Fatores divergentes ou sem confirmação. Pontuação heurística " + confidence + "/100."
            }
        }
        return FrameInfo(width, height, totalSamples, (totalLuma / totalSamples).toInt(), signal, detail)
    }
}
