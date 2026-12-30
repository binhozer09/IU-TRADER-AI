package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Assinatura leve da cena do gráfico num quadro: nº de candles, região
 * detectada, colunas coloridas e uma grade amostrada de cores
 * (verde/vermelho/fundo) fora da janela flutuante. Serve para perceber
 * troca de gráfico/timeframe sem guardar o quadro inteiro.
 */
class SceneSignature(
    val candleCount: Int,
    val region: RectPx?,
    val coloredColumns: Int,
    val cells: IntArray,
    val screenW: Int,
    val screenH: Int,
    /** 1.7: escala do gráfico (zoom) — largura e espaçamento medianos. */
    val medianCandleWidthPx: Double = 0.0,
    val medianSpacingPx: Double = 0.0
)

object SceneSignatures {
    const val GRID_X = 48
    const val GRID_Y = 27

    private fun isRedSwapped(p: Int): Boolean {
        val r = p and 0xFF; val g = (p shr 8) and 0xFF; val b = (p shr 16) and 0xFF
        return r > 70 && r - g > 28 && r - b > 28
    }

    fun from(pixels: IntArray, width: Int, height: Int,
             exclude: List<RectPx>, det: DetectionResult,
             rbSwapped: Boolean = false): SceneSignature {
        val cells = IntArray(GRID_X * GRID_Y)
        for (gy in 0 until GRID_Y) {
            val y = ((gy + 0.5) * height / GRID_Y).toInt().coerceIn(0, height - 1)
            for (gx in 0 until GRID_X) {
                val x = ((gx + 0.5) * width / GRID_X).toInt().coerceIn(0, width - 1)
                cells[gy * GRID_X + gx] = when {
                    exclude.any { it.contains(x, y) } -> 3 // janela: ignorar
                    CandleDetector.isGreen(pixels[y * width + x]) -> 1
                    (if (rbSwapped) isRedSwapped(pixels[y * width + x])
                     else CandleDetector.isRed(pixels[y * width + x])) -> 2
                    else -> 0
                }
            }
        }
        fun median(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid]
            else (sorted[mid - 1] + sorted[mid]) / 2
        }
        val widths = det.candles.map { it.widthPx.toDouble() }
        val spacings = det.candles.zipWithNext { a, b ->
            (b.centerX - a.centerX).toDouble()
        }.filter { it > 0 }
        return SceneSignature(det.candles.size, det.chartRegion,
            det.coloredColumns, cells, width, height,
            median(widths), median(spacings))
    }

    /** Fração de células comparáveis que mudaram de cor (0..1). */
    fun cellDiff(a: SceneSignature, b: SceneSignature): Double {
        var compared = 0; var changed = 0
        val n = minOf(a.cells.size, b.cells.size)
        for (i in 0 until n) {
            if (a.cells[i] == 3 || b.cells[i] == 3) continue
            compared++
            if (a.cells[i] != b.cells[i]) changed++
        }
        return if (compared == 0) 0.0 else changed.toDouble() / compared
    }
}

/**
 * Detecta mudança brusca de cena (troca de gráfico/timeframe) entre
 * quadros processados. Exige a mudança em 2 quadros seguidos e respeita
 * um intervalo mínimo entre calibragens automáticas, para não
 * recalibrar a cada quadro normal (candle formando, preço andando).
 */
class SceneChangeDetector(private val cooldownMs: Long = 8_000) {
    private var baseline: SceneSignature? = null
    private var pending = 0
    private var lastCalibrationAt = -100_000L

    @Synchronized fun reset() { baseline = null; pending = 0 }

    /** Marca calibragem feita (manual ou automática) nesta cena. */
    @Synchronized fun markCalibrated(sig: SceneSignature, now: Long) {
        baseline = sig; pending = 0; lastCalibrationAt = now
    }

    /**
     * Observa um quadro. Devolve o motivo se deve recalibrar agora
     * (mudança brusca confirmada), ou null.
     */
    @Synchronized fun observe(sig: SceneSignature, now: Long): String? {
        val base = baseline
        if (base == null || base.screenW != sig.screenW || base.screenH != sig.screenH) {
            baseline = sig; pending = 0; return null
        }
        val reason = abruptReason(base, sig)
        if (reason == null) {
            pending = 0
            // Cena normal: acompanha a evolução devagar.
            if (SceneSignatures.cellDiff(base, sig) < 0.20) baseline = sig
            return null
        }
        pending++
        if (pending < 2) return null
        if (now - lastCalibrationAt < cooldownMs) return null
        markCalibrated(sig, now)
        return reason
    }

    private fun abruptReason(base: SceneSignature, sig: SceneSignature): String? {
        var signals = 0
        val reasons = mutableListOf<String>()

        val candleDiff = abs(sig.candleCount - base.candleCount)
        val candleBase = maxOf(base.candleCount, 1)
        if (candleDiff >= 6 && candleDiff.toDouble() / candleBase >= 0.35) {
            signals++; reasons.add("candles ${base.candleCount}->${sig.candleCount}")
        }
        val colBase = maxOf(base.coloredColumns, 1)
        if (abs(sig.coloredColumns - base.coloredColumns).toDouble() / colBase >= 0.45) {
            signals++; reasons.add("colunasColoridas ${base.coloredColumns}->${sig.coloredColumns}")
        }
        val ra = base.region; val rb = sig.region
        if (ra != null && rb != null && ra.width > 0 && ra.height > 0) {
            val wChange = abs(rb.width - ra.width).toDouble() / ra.width
            val hChange = abs(rb.height - ra.height).toDouble() / ra.height
            val cxShift = abs((rb.left + rb.right) - (ra.left + ra.right)).toDouble() / 2 / sig.screenW
            val cyShift = abs((rb.top + rb.bottom) - (ra.top + ra.bottom)).toDouble() / 2 / sig.screenH
            if (wChange >= 0.25 || hChange >= 0.25 || cxShift >= 0.18 || cyShift >= 0.18) {
                signals++; reasons.add("regiao $ra->$rb")
            }
        }
        // Zoom/mudança de escala: largura e espaçamento dos candles
        // mudando juntos (sem trocar de gráfico) também recalibra.
        if (base.medianCandleWidthPx > 0 && sig.medianCandleWidthPx > 0 &&
            base.medianSpacingPx > 0 && sig.medianSpacingPx > 0) {
            val wChange = abs(sig.medianCandleWidthPx - base.medianCandleWidthPx) /
                base.medianCandleWidthPx
            val sChange = abs(sig.medianSpacingPx - base.medianSpacingPx) /
                base.medianSpacingPx
            if (wChange >= 0.30 && sChange >= 0.30) {
                signals += 2
                reasons.add("zoom/escala larguraCandle ${"%.0f".format(base.medianCandleWidthPx)}->${"%.0f".format(sig.medianCandleWidthPx)} espacamento ${"%.0f".format(base.medianSpacingPx)}->${"%.0f".format(sig.medianSpacingPx)}")
            } else if (wChange >= 0.45 || sChange >= 0.45) {
                signals++
                reasons.add("escala larguraCandle ${"%.0f".format(base.medianCandleWidthPx)}->${"%.0f".format(sig.medianCandleWidthPx)} espacamento ${"%.0f".format(base.medianSpacingPx)}->${"%.0f".format(sig.medianSpacingPx)}")
            }
        }
        val diff = SceneSignatures.cellDiff(base, sig)
        if (diff >= 0.38) { signals++; reasons.add("pixelsMudaram=${"%.2f".format(diff)}") }

        return if (signals >= 2 || diff >= 0.55) reasons.joinToString(", ") else null
    }
}
