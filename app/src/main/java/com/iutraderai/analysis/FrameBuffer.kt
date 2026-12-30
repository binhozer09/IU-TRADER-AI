package com.iutraderai.analysis

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Conversão e validação do buffer de um quadro capturado.
 *
 * A orientação/dimensões vêm sempre do quadro real (largura e altura do
 * Image), nunca de valores fixos de retrato: em paisagem, largura > altura
 * e a prévia usa exatamente essa proporção. Trocar largura/altura aqui era
 * a causa de prévia pequena com faixas pretas e de região analisada errada.
 */
object FrameBuffer {

    data class Frame(val pixels: IntArray, val width: Int, val height: Int, val rbSwapped: Boolean = false)

    /**
     * @param buffer plano RGBA_8888
     * @param pixelStride bytes por pixel (esperado 4)
     * @param rowStride bytes por linha (>= width*pixelStride)
     * Retorna null e registra o motivo via [onError] se inválido.
     */
    fun toArgb(buffer: ByteBuffer, width: Int, height: Int,
               pixelStride: Int, rowStride: Int,
               rawRgba: Boolean = false,
               reuse: IntArray? = null,
               onError: (String) -> Unit = {}): Frame? {
        if (width <= 0 || height <= 0) { onError("dimensões inválidas ${width}x$height"); return null }
        if (pixelStride < 3 || pixelStride > 8) { onError("pixelStride inválido: $pixelStride"); return null }
        if (rowStride < width * pixelStride) {
            onError("rowStride $rowStride menor que width*pixelStride ${width * pixelStride}"); return null
        }
        val needed = rowStride * (height - 1) + width * pixelStride
        if (buffer.capacity() < needed) {
            onError("buffer ${buffer.capacity()} bytes menor que o necessário $needed"); return null
        }
        val out = if (reuse != null && reuse.size >= width * height) reuse
                  else IntArray(width * height)
        // Caminho rápido RGBA_8888: cópia de ints em bloco por linha e
        // troca R/B no lugar, sem montar pixel a pixel.
        if (pixelStride == 4 && rowStride % 4 == 0) {
            val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val ints = dup.asIntBuffer()
            val rowInts = rowStride / 4
            for (y in 0 until height) {
                ints.position(y * rowInts)
                ints.get(out, y * width, width)
                if (rawRgba) continue
                val off = y * width
                for (x in 0 until width) {
                    val v = out[off + x]
                    out[off + x] = (v and 0xFF00FF00.toInt()) or
                        ((v shr 16) and 0xFF) or ((v and 0xFF) shl 16)
                }
            }
            return Frame(out, width, height, rbSwapped = rawRgba)
        }
        val dup = buffer.duplicate()
        val row = ByteArray(rowStride)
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
}
