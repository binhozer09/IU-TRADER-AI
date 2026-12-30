package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test

/**
 * 1.61: regressão relatada na 1.60 — gráfico descendo no vermelho
 * mostrando "Alta fraca" e movimento parado. Quadro sintético com
 * candles vermelhos descendo tem que detectar BAIXA, tendência BAIXA
 * e movimento DESCENDO; verdes subindo, o contrário — nos dois
 * caminhos de cópia (ARGB antigo e cru RGBA da 1.60).
 */
class Regressao161Test {

    private val green = (0xFF shl 24) or (0x00 shl 16) or (0xC8 shl 8) or 0x40
    private val red = (0xFF shl 24) or (0xE0 shl 16) or (0x20 shl 8) or 0x20
    private val bg = (0xFF shl 24) or (0x0D shl 16) or (0x19 shl 8) or 0x33

    private fun swapRB(v: Int): Int =
        (v and 0xFF00FF00.toInt()) or ((v shr 16) and 0xFF) or ((v and 0xFF) shl 16)

    private fun chart(descending: Boolean): Pair<IntArray, Pair<Int, Int>> {
        val w = 1400; val h = 800
        val px = IntArray(w * h) { bg }
        val color = if (descending) red else green
        for (i in 0 until 14) {
            val cx = 90 + i * 95
            // Descendo: topo cada vez mais baixo na tela (y maior).
            val top = if (descending) 120 + i * 32 else 540 - i * 32
            val bottom = top + 90
            for (y in (top - 20)..(bottom + 20)) px[y * w + cx] = color
            for (y in top..bottom) for (x in (cx - 22) until (cx + 22)) px[y * w + x] = color
        }
        return px to (w to h)
    }

    @Test fun vermelhosDescendoBaixaNosDoisCaminhos() {
        val (px, dim) = chart(descending = true)
        val (w, h) = dim
        for (raw in listOf(false, true)) {
            val input = if (raw) IntArray(px.size) { swapRB(px[it]) } else px
            val det = CandleDetector.detect(input, w, h, rbSwapped = raw)
            assertTrue("raw=$raw candles=${det.candles.size}", det.candles.size >= 10)
            assertTrue("raw=$raw direções=${det.candles.map { it.direction }}",
                det.candles.all { it.direction == CandleDirection.BAIXA })
            assertEquals("raw=$raw movimento", CandleDirection.BAIXA,
                MovementDirection.fromCandles(det.candles))
            val reading = AnalysisEngine.analyze(det.candles)
            assertEquals("raw=$raw tendência score=${reading.score}",
                Trend.BAIXA, reading.trend)
        }
    }

    @Test fun verdesSubindoAltaNosDoisCaminhos() {
        val (px, dim) = chart(descending = false)
        val (w, h) = dim
        for (raw in listOf(false, true)) {
            val input = if (raw) IntArray(px.size) { swapRB(px[it]) } else px
            val det = CandleDetector.detect(input, w, h, rbSwapped = raw)
            assertTrue("raw=$raw candles=${det.candles.size}", det.candles.size >= 10)
            assertTrue("raw=$raw direções=${det.candles.map { it.direction }}",
                det.candles.all { it.direction == CandleDirection.ALTA })
            assertEquals("raw=$raw movimento", CandleDirection.ALTA,
                MovementDirection.fromCandles(det.candles))
            val reading = AnalysisEngine.analyze(det.candles)
            assertEquals("raw=$raw tendência score=${reading.score}",
                Trend.ALTA, reading.trend)
        }
    }
}
