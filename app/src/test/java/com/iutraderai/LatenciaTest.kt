package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test

/**
 * 1.60: caminho rápido sem a passada de troca R/B em tela cheia.
 * A cópia crua RGBA (rbSwapped) tem que detectar exatamente os
 * mesmos candles/direções que o caminho ARGB antigo.
 */
class LatenciaTest {

    private val green = (0xFF shl 24) or (0x00 shl 16) or (0xC8 shl 8) or 0x40
    private val red = (0xFF shl 24) or (0xE0 shl 16) or (0x20 shl 8) or 0x20
    private val bg = (0xFF shl 24) or (0x0D shl 16) or (0x19 shl 8) or 0x33

    private fun swapRB(v: Int): Int =
        (v and 0xFF00FF00.toInt()) or ((v shr 16) and 0xFF) or ((v and 0xFF) shl 16)

    @Test fun copiaCruaDetectaIgualAoArgb() {
        val w = 1200; val h = 700
        val px = IntArray(w * h) { bg }
        val tops = listOf(300, 260, 340, 380, 320, 220, 200, 280, 300, 240, 210, 270)
        for (i in tops.indices) {
            val cx = 90 + i * 90
            val up = i % 3 != 2
            val color = if (up) green else red
            val top = tops[i]; val bottom = top + 110
            for (y in (top - 25)..(bottom + 25)) px[y * w + cx] = color
            for (y in top..bottom) for (x in (cx - 20) until (cx + 20)) px[y * w + x] = color
        }
        val argb = CandleDetector.detect(px, w, h)
        val raw = IntArray(px.size) { swapRB(px[it]) }
        val cru = CandleDetector.detect(raw, w, h, rbSwapped = true)
        assertTrue("candles argb=${argb.candles.size}", argb.candles.size >= 8)
        assertEquals(argb.candles.size, cru.candles.size)
        assertEquals(argb.candles.map { it.direction }, cru.candles.map { it.direction })
        assertEquals(argb.candles.map { it.centerX }, cru.candles.map { it.centerX })
        assertEquals(argb.coloredColumns, cru.coloredColumns)
    }
}
