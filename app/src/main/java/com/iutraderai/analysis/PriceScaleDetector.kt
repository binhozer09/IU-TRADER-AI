package com.iutraderai.analysis

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

data class PriceTick(val price: Double, val y: Float)

class PriceScale(private val ticks: List<PriceTick>) {
    /** Interpola o preço real correspondente a uma coordenada vertical. */
    fun priceAt(y: Float): Double? {
        if (ticks.size < 2) return null
        val ordered = ticks.sortedBy { it.y }
        val pair = ordered.zipWithNext().minByOrNull { (a, b) ->
            when {
                y < a.y -> a.y - y
                y > b.y -> y - b.y
                else -> 0f
            }
        } ?: return null
        val (a, b) = pair
        if (kotlin.math.abs(b.y - a.y) < 2f) return null
        val t = (y - a.y) / (b.y - a.y)
        return a.price + (b.price - a.price) * t
    }

    /** Converte o preço gravado na entrada para a posição atual após zoom/escala. */
    fun yFor(price: Double): Float? {
        if (!price.isFinite() || ticks.size < 2) return null
        val ordered = ticks.sortedBy { it.price }
        val pair = ordered.zipWithNext().firstOrNull { (a, b) ->
            price >= minOf(a.price, b.price) && price <= maxOf(a.price, b.price)
        } ?: return null
        val (a, b) = pair
        if (kotlin.math.abs(b.price - a.price) < 1e-10) return null
        val t = (price - a.price) / (b.price - a.price)
        return (a.y + (b.y - a.y) * t).toFloat()
    }

    fun describe() = ticks.joinToString { "${"%.6f".format(it.price)}@ ${it.y.toInt()}" }
}

/**
 * Lê os valores numéricos do eixo de preços à direita do gráfico.
 * A posição da linha é então calculada pelo preço absoluto da entrada,
 * não por uma fração da altura que muda quando a corretora aplica zoom.
 */
object PriceScaleDetector {
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    fun detect(pixels: IntArray, width: Int, height: Int, region: RectPx?): PriceScale? {
        if (region == null || width <= 0 || height <= 0 || pixels.size < width * height) return null
        val bitmap = try { Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888) }
            catch (_: Throwable) { return null }
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(recognizer.process(image), 450, TimeUnit.MILLISECONDS)
            val ticks = mutableListOf<PriceTick>()
            for (block in result.textBlocks) for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val cx = box.centerX()
                val cy = box.centerY().toFloat()
                if (cx < region.left + region.width * 0.68f ||
                    cy < region.top || cy >= region.bottom) continue
                val raw = Regex("(?<!\\d)\\d{1,4}[,.]\\d{2,4}(?!\\d)")
                    .find(line.text)?.value ?: continue
                val normalized = raw.replace(',', '.')
                val value = normalized.toDoubleOrNull() ?: continue
                if (value.isFinite()) ticks += PriceTick(value, cy)
            }
            val unique = ticks.distinctBy { "${"%.5f".format(it.price)}:${(it.y / 3f).toInt()}" }
            if (unique.size >= 2) PriceScale(unique) else null
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }
}
