package com.iutraderai.analysis

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Lê o número exibido junto à faixa de preço atual, no lado direito do gráfico.
 * A linha horizontal serve para localizar verticalmente a etiqueta; o resultado
 * devolvido é sempre o valor numérico reconhecido pelo ML Kit.
 */
class PriceQuoteReader {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var lastAttemptAt = Long.MIN_VALUE
    private var lastQuote = Double.NaN
    private var lastQuoteAt = Long.MIN_VALUE

    /**
     * Converte números reconhecidos em formatos comuns:
     * 1.234,56 -> 1234.56
     * 1,234.56 -> 1234.56
     * 1234,56789 -> 1234.56789
     * 1234.56789 -> 1234.56789
     */
    private fun parseQuote(raw: String): Double? {
        var value = raw
            .replace(" ", "")
            .replace("\u00A0", "")
            .replace(Regex("[^0-9,.]"), "")
        if (value.isEmpty() || value.none { it.isDigit() }) return null

        val comma = value.lastIndexOf(',')
        val dot = value.lastIndexOf('.')
        value = when {
            comma >= 0 && dot >= 0 -> {
                val decimal = if (comma > dot) ',' else '.'
                val grouping = if (decimal == ',') '.' else ','
                value.replace(grouping.toString(), "").replace(decimal, '.')
            }
            comma >= 0 -> value.replace(',', '.')
            else -> value
        }
        if (value.count { it == '.' } > 1) return null
        val number = value.toDoubleOrNull() ?: return null
        return number.takeIf { it.isFinite() && it > 0.0 }
    }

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
        if (region == null || width <= 0 || height <= 0 || pixels.size < width * height ||
            priceLineY < 0) return null

        if (lastAttemptAt != Long.MIN_VALUE && nowMs - lastAttemptAt < 450L) {
            // Leitura forçada nunca devolve valor antigo; apenas aguarda a próxima
            // amostra quando ainda estamos dentro do intervalo mínimo entre OCRs.
            if (forceFresh) return null
            return lastQuote.takeIf { it.isFinite() && nowMs - lastQuoteAt <= 900L }
        }
        lastAttemptAt = nowMs

        // A etiqueta numérica fica junto à extremidade direita da faixa.
        // Aumenta a largura da busca para tolerar pequenas variações do layout.
        val left = (region.right - (region.width * 0.48f).toInt()).coerceIn(0, width - 1)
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
        val enlarged = Bitmap.createScaledBitmap(bitmap, cropWidth * 2, cropHeight * 2, true)
        try {
            val result = Tasks.await(
                recognizer.process(InputImage.fromBitmap(enlarged, 0)),
                2200L,
                TimeUnit.MILLISECONDS
            )
            data class Candidate(val value: Double, val distance: Int, val decimals: Int, val x: Int)
            val candidates = mutableListOf<Candidate>()
            val maxVerticalDistance = maxOf(64, (region.height * 0.14f).toInt())

            fun addCandidate(raw: String, scaledX: Int, scaledY: Int) {
                val centerX = scaledX / 2
                val centerY = top + scaledY / 2
                // O recorte já é da borda direita; mantém preferência por números
                // próximos da extremidade, mas aceita etiquetas um pouco deslocadas.
                if (centerX < cropWidth * 0.28f) return
                val distance = kotlin.math.abs(centerY - priceLineY)
                if (distance > maxVerticalDistance) return
                val parsed = parseQuote(raw) ?: return
                val cleaned = raw.replace(Regex("[^0-9,.]"), "")
                val decimals = cleaned.substringAfterLast('.', "").let { afterDot ->
                    if (cleaned.contains('.')) afterDot.length
                    else cleaned.substringAfterLast(',', "").length
                }
                candidates.add(Candidate(parsed, distance, decimals, centerX))
            }

            for (block in result.textBlocks) {
                for (line in block.lines) {
                    val lineBox = line.boundingBox
                    if (lineBox != null) addCandidate(line.text, lineBox.centerX(), lineBox.centerY())
                    for (element in line.elements) {
                        val box = element.boundingBox ?: continue
                        addCandidate(element.text, box.centerX(), box.centerY())
                    }
                }
            }

            // Primeiro escolhe a etiqueta mais próxima da altura da faixa;
            // em empate, prioriza o número com mais casas decimais e mais à direita.
            val best = candidates.minWithOrNull(
                compareBy<Candidate> { it.distance }
                    .thenByDescending { it.decimals }
                    .thenByDescending { it.x }
            )?.value

            if (best != null) {
                lastQuote = best
                lastQuoteAt = nowMs
            }
            return best
        } catch (_: Throwable) {
            return if (forceFresh) null
                else lastQuote.takeIf { it.isFinite() && nowMs - lastQuoteAt <= 900L }
        } finally {
            enlarged.recycle()
            bitmap.recycle()
        }
    }
}
