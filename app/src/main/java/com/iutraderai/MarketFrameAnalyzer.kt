package com.iutraderai

import android.media.Image
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Validador inicial do fluxo de captura.
 * Não classifica CALL/PUT: a imagem da tela inteira não é suficiente para
 * identificar candles com segurança sem calibrar a região do gráfico.
 */
object MarketFrameAnalyzer {
    data class FrameInfo(val width: Int, val height: Int, val sampledPixels: Int, val averageLuma: Int)

    fun inspect(image: Image): FrameInfo? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer: ByteBuffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride < 4 || image.width <= 0 || image.height <= 0) return null

        val stepX = max(1, image.width / 48)
        val stepY = max(1, image.height / 48)
        var total = 0L
        var count = 0
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                val index = y * rowStride + x * pixelStride
                if (index + 2 < buffer.limit()) {
                    val r = buffer.get(index).toInt() and 0xFF
                    val g = buffer.get(index + 1).toInt() and 0xFF
                    val b = buffer.get(index + 2).toInt() and 0xFF
                    total += (0.2126 * r + 0.7152 * g + 0.0722 * b).toInt()
                    count++
                }
                x += stepX
            }
            y += stepY
        }
        if (count == 0) return null
        return FrameInfo(image.width, image.height, count, (total / count).toInt())
    }
}
