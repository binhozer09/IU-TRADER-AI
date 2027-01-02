package com.iutraderai.analysis

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Lê numericamente a etiqueta de cotação no lado direito do gráfico.
 * A posição Y da linha é usada apenas para escolher o texto mais próximo;
 * o resultado da operação usa o número reconhecido, nunca coordenadas.
 */
class PriceQuoteReader {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var lastAttemptAt = Long.MIN_VALUE
    private var lastQuote = Double.NaN
    private var lastQuoteAt = Long.MIN_VALUE

    @Synchronized
    fun read(
        pixels: IntArray,
        width: Int,
        height: Int,
        region: RectPx?,
        priceLineY: Int,
        nowMs: Long,
        forceFresh: Boolean = false
    ): Double? {
        if (region == null || width <= 0 || height <= 0 || pixels.size < width * height) return null
        if (!forceFresh && lastAttemptAt != Long.MIN_VALUE && nowMs - lastAttemptAt < 700L) {
            return lastQuote.takeIf { it.isFinite() && nowMs - lastQuoteAt <= 1200L }
        }
        lastAttemptAt = nowMs

        val left = (region.right - (region.width * 0.38f).toInt()).coerceIn(0, width - 1)
        val right = region.right.coerceIn(left + 1, width)
        val top = region.top.coerceIn(0, height - 1)
        val bottom = region.bottom.coerceIn(top + 1, height)
        val cropWidth = right - left
        val cropHeight = bottom - top
        if (cropWidth < 30 || cropHeight < 30) return null

        val cropPixels = IntArray(cropWidth * cropHeight)
        for (y in 0 until cropHeight) {
            System.arraycopy(pixels, (top + y) * width + left, cropPixels, y * cropWidth, cropWidth)
        }
        val bitmap = Bitmap.createBitmap(cropPixels, cropWidth, cropHeight, Bitmap.Config.ARGB_8888)
        try {
            val result = Tasks.await(
                recognizer.process(InputImage.fromBitmap(bitmap, 0)),
                1600L,
                TimeUnit.MILLISECONDS
            )
            val candidates = mutableListOf<Triple<Double, Int, Int>>()
            fun addCandidate(raw: String, centerX: Int, centerY: Int) {
                if (centerX < cropWidth * 0.48f) return
                val normalized = raw.replace(" ", "").replace(",", ".")
                    .replace(Regex("[^0-9.]"), "")
                if (normalized.count { it == '.' } > 1) return
                if (normalized.length < 3 || normalized.length > 18) return
                val value = normalized.toDoubleOrNull() ?: return
                if (!value.isFinite() || value <= 0.0) return
                candidates.add(Triple(value, kotlin.math.abs(centerY - priceLineY),
                    normalized.substringAfter('.', "").length))
            }
            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val lineBox = line.boundingBox
                    if (lineBox != null) addCandidate(line.text, lineBox.centerX(), top + lineBox.centerY())
                    for (element in line.elements) {
                        val box = element.boundingBox ?: continue
                        addCandidate(element.text, box.centerX(), top + box.centerY())
                    }
                }
            }
            val precise = candidates.filter { it.third >= 4 }
            val best = (precise.ifEmpty { candidates })
                .minWithOrNull(compareBy<Triple<Double, Int, Int>> { it.second }.thenByDescending { it.third })
                ?.first
            if (best != null) {
                lastQuote = best
                lastQuoteAt = nowMs
            }
            return best
        } catch (_: Throwable) {
            // Uma leitura forçada no fechamento nunca pode devolver cotação antiga.
            return if (forceFresh) null
                else lastQuote.takeIf { it.isFinite() && nowMs - lastQuoteAt <= 1200L }
        } finally {
            bitmap.recycle()
        }
    }
}
