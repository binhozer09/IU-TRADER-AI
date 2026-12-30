package com.iutraderai.analysis

/**
 * Detecta a linha horizontal clara da cotação atual no gráfico capturado.
 * Não tenta ler o número da cotação (OCR); mede a posição vertical da linha
 * pontilhada que acompanha o preço em tempo real.
 */
data class LivePriceLine(
    val y: Int,
    val normalizedPrice: Double,
    val confidence: Double,
    val brightPixels: Int
)

object LivePriceLineDetector {
    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
        region: RectPx?,
        exclude: List<RectPx> = emptyList()
    ): LivePriceLine? {
        if (region == null || width <= 0 || height <= 0 ||
            pixels.size < width * height || region.width < 40 || region.height < 30) return null

        val left = region.left.coerceIn(0, width - 1)
        val right = region.right.coerceIn(left + 1, width)
        val top = (region.top + region.height / 12).coerceIn(0, height - 1)
        val bottom = (region.bottom - region.height / 12).coerceIn(top + 1, height)
        val rowCounts = IntArray(bottom - top)
        val rowFirst = IntArray(bottom - top) { right }
        val rowLast = IntArray(bottom - top) { -1 }

        for (y in top until bottom) {
            val ri = y - top
            val offset = y * width
            val intervals = CandleDetector.rowIntervals(exclude, y, width)
            var iv = 0
            for (x in left until right) {
                while (iv < intervals.size && x >= intervals[iv].last + 1) iv++
                if (iv < intervals.size && x >= intervals[iv].first) continue
                val p = pixels[offset + x]
                val a = (p ushr 24) and 0xFF
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                // Linha de preço costuma ser branca/cinza muito clara;
                // linhas de grade são escuras e candles são verdes/vermelhos.
                val brightNeutral = a > 150 && r >= 175 && g >= 175 && b >= 175 &&
                    kotlin.math.abs(r - g) <= 38 &&
                    kotlin.math.abs(g - b) <= 38 &&
                    kotlin.math.abs(r - b) <= 45
                if (brightNeutral) {
                    rowCounts[ri]++
                    if (x < rowFirst[ri]) rowFirst[ri] = x
                    if (x > rowLast[ri]) rowLast[ri] = x
                }
            }
        }

        var best = -1
        var bestScore = 0.0
        for (i in rowCounts.indices) {
            val span = rowLast[i] - rowFirst[i] + 1
            val count = rowCounts[i]
            val score = count.toDouble() + span * 0.025
            if (span >= region.width * 0.28 && count >= kotlin.math.max(10, (region.width * 0.025).toInt()) && score > bestScore) {
                best = i
                bestScore = score
            }
        }
        if (best < 0) return null

        // Consolida pequenas variações de espessura da mesma linha.
        var weightedY = 0.0
        var weights = 0.0
        for (i in (best - 2).coerceAtLeast(0)..(best + 2).coerceAtMost(rowCounts.lastIndex)) {
            val weight = rowCounts[i].toDouble()
            weightedY += (top + i) * weight
            weights += weight
        }
        val y = if (weights > 0) (weightedY / weights).toInt() else top + best
        val normalized = ((region.bottom - 1 - y).toDouble() / (region.height - 1).coerceAtLeast(1))
            .coerceIn(0.0, 1.0)
        val confidence = (rowCounts[best].toDouble() / (region.width * 0.12)).coerceIn(0.0, 1.0)
        return LivePriceLine(y, normalized, confidence, rowCounts[best])
    }
}
