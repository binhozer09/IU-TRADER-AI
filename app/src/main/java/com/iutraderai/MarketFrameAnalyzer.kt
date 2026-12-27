package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Leitura visual heurística de candles coloridos.
 * Não é modelo treinado nem promessa de rentabilidade: a região do gráfico,
 * as cores e o timeframe da corretora precisam ser conferidos no aparelho.
 */
object MarketFrameAnalyzer {
    data class FrameInfo(
        val width: Int,
        val height: Int,
        val sampledPixels: Int,
        val averageLuma: Int,
        val signal: String,
        val detail: String
    )

    private data class CandleColor(val x: Int, val green: Int, val red: Int) {
        val direction: Int get() = if (green > red) 1 else -1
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
                    // Detecta tons comuns de candle verde/vermelho, ignorando cinzas.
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

        val recent = candles.takeLast(7)
        val greenCount = recent.count { it.green > it.red }
        val redCount = recent.size - greenCount
        val signal: String
        val detail: String
        if (recent.size < 5) {
            signal = "AGUARDANDO"
            detail = "Não consegui identificar 5 candles com confiança. Ajuste o gráfico/zoom."
        } else {
            val lastThree = recent.takeLast(3)
            val allGreen = lastThree.all { it.green > it.red * 1.25 }
            val allRed = lastThree.all { it.red > it.green * 1.25 }
            val greenMajority = greenCount >= 5
            val redMajority = redCount >= 5
            when {
                allGreen && greenMajority -> {
                    signal = "VIÉS DE ALTA"
                    detail = "Candles recentes predominantemente verdes. Não é confirmação de entrada."
                }
                allRed && redMajority -> {
                    signal = "VIÉS DE BAIXA"
                    detail = "Candles recentes predominantemente vermelhos. Não é confirmação de entrada."
                }
                else -> {
                    signal = "AGUARDANDO"
                    detail = "Candles mistos ou sem concordância suficiente. Evite entrada forçada."
                }
            }
        }
        return FrameInfo(width, height, totalSamples, (totalLuma / totalSamples).toInt(), signal, detail)
    }
}
