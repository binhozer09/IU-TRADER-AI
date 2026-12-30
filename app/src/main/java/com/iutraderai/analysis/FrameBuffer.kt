package com.iutraderai.analysis

import java.nio.ByteBuffer

/**
 * Conversão e validação do buffer de um quadro capturado.
 *
 * A orientação/dimensões vêm sempre do quadro real (largura e altura do
 * Image), nunca de valores fixos de retrato: em paisagem, largura > altura
 * e a prévia usa exatamente essa proporção. Trocar largura/altura aqui era
 * a causa de prévia pequena com faixas pretas e de região analisada errada.
 */
object FrameBuffer {

    data class Frame(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * @param buffer plano RGBA_8888
     * @param pixelStride bytes por pixel (esperado 4)
     * @param rowStride bytes por linha (>= width*pixelStride)
     * Retorna null e registra o motivo via [onError] se inválido.
     */
    fun toArgb(buffer: ByteBuffer, width: Int, height: Int,
               pixelStride: Int, rowStride: Int,
               onError: (String) -> Unit = {},
               reusePixels: IntArray? = null,
               reuseRow: ByteArray? = null): Frame? {
        if (width <= 0 || height <= 0) { onError("dimensões inválidas ${width}x$height"); return null }
        if (pixelStride < 3 || pixelStride > 8) { onError("pixelStride inválido: $pixelStride"); return null }
        if (rowStride < width * pixelStride) {
            onError("rowStride $rowStride menor que width*pixelStride ${width * pixelStride}"); return null
        }
        val needed = rowStride * (height - 1) + width * pixelStride
        if (buffer.capacity() < needed) {
            onError("buffer ${buffer.capacity()} bytes menor que o necessário $needed"); return null
        }
        // Reuso de buffers entre quadros: sem alocar IntArray/ByteArray
        // novos a cada quadro (GC era parte do atraso do espelho).
        val out = if (reusePixels != null && reusePixels.size >= width * height) reusePixels
                  else IntArray(width * height)
        val dup = buffer.duplicate()
        val row = if (reuseRow != null && reuseRow.size >= rowStride) reuseRow
                  else ByteArray(rowStride)
        for (y in 0 until height) {
            dup.position(y * rowStride)
            val toRead = minOf(rowStride, dup.remaining())
            dup.get(row, 0, toRead)
            var x = 0
            var i = 0
            while (x < width) {
                val r = row[i].toInt() and 0xFF
                val g = row[i + 1].toInt() and 0xFF
                val b = row[i + 2].toInt() and 0xFF
                val a = if (pixelStride >= 4) row[i + 3].toInt() and 0xFF else 0xFF
                out[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                x++; i += pixelStride
            }
        }
        return Frame(out, width, height)
    }

    /**
     * Miniatura do espelho direto dos pixels do quadro, sem criar o
     * Bitmap em tamanho cheio nem escalar depois: uma passada só,
     * cores intactas (verde continua verde, vermelho continua vermelho).
     * Retorna pixels da miniatura e sua altura.
     */
    /**
     * Miniatura do espelho direto do buffer RGBA capturado, amostrando
     * só os pixels da miniatura: publica o espelho ANTES da conversão
     * do quadro inteiro, sem esperar análise nenhuma. Cores intactas.
     */
    fun thumbnailFromRgba(buffer: ByteBuffer, width: Int, height: Int,
                          pixelStride: Int, rowStride: Int, targetW: Int,
                          reuse: IntArray? = null): Pair<IntArray, Int> {
        val tw = minOf(targetW, width).coerceAtLeast(1)
        val th = (tw.toFloat() * height / width).toInt().coerceAtLeast(1)
        val out = if (reuse != null && reuse.size >= tw * th) reuse else IntArray(tw * th)
        val dup = buffer.duplicate()
        for (y in 0 until th) {
            val srcRow = (y * height / th) * rowStride
            val dstRow = y * tw
            for (x in 0 until tw) {
                val i = srcRow + (x * width / tw) * pixelStride
                val r = dup.get(i).toInt() and 0xFF
                val g = dup.get(i + 1).toInt() and 0xFF
                val b = dup.get(i + 2).toInt() and 0xFF
                val a = if (pixelStride >= 4) dup.get(i + 3).toInt() and 0xFF else 0xFF
                out[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out to th
    }

    fun downsample(pixels: IntArray, width: Int, height: Int, targetW: Int): Pair<IntArray, Int> {
        val tw = minOf(targetW, width).coerceAtLeast(1)
        val th = (tw.toFloat() * height / width).toInt().coerceAtLeast(1)
        val out = IntArray(tw * th)
        for (y in 0 until th) {
            val sy = y * height / th
            val srcRow = sy * width
            val dstRow = y * tw
            for (x in 0 until tw) out[dstRow + x] = pixels[srcRow + x * width / tw]
        }
        return out to th
    }
}
