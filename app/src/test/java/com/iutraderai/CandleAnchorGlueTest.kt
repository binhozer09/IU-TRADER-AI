package com.iutraderai

import com.iutraderai.analysis.Candle
import com.iutraderai.analysis.CandleAnchorTracker
import com.iutraderai.analysis.CandleDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.abs

/** Linha grudada no candle: zoom/rolagem do gráfico move o Y junto. */
class CandleAnchorGlueTest {
    private fun candle(i: Int, top: Int, span: Int, up: Boolean, bodyFrac: Double): Candle {
        val body = (span * bodyFrac).toInt()
        val bodyTop = top + (span - body) / 3
        // OHLC normalizado coerente com os pixels (região 0..1000).
        fun price(y: Int) = 1.0 - y / 1000.0
        val open = price(bodyTop + body)
        val close = price(bodyTop)
        return Candle(
            centerX = 100 + i * 40, widthPx = 24,
            direction = if (up) CandleDirection.ALTA else CandleDirection.BAIXA,
            open = if (up) open else close, high = price(top),
            low = price(top + span), close = if (up) close else open,
            bodyTopPx = bodyTop, bodyBottomPx = bodyTop + body,
            wickTopPx = top, wickBottomPx = top + span
        )
    }

    private fun chart(): List<Candle> = listOf(
        candle(0, 300, 120, true, 0.5), candle(1, 260, 90, false, 0.3),
        candle(2, 320, 160, true, 0.7), candle(3, 240, 80, true, 0.25),
        candle(4, 380, 110, false, 0.55), candle(5, 290, 140, false, 0.4),
        candle(6, 350, 95, true, 0.6), candle(7, 270, 130, false, 0.35),
        candle(8, 310, 100, true, 0.45), candle(9, 330, 150, true, 0.65)
    )

    @Test fun acompanhaZoomEDeslocamento() {
        val entryY = 360
        val anchors = CandleAnchorTracker.captureAll(chart(), entryY)
        assertEquals(true, anchors.isNotEmpty())
        // Zoom 1.6x + gráfico desceu 80px: y' = 1.6*y + 80.
        val moved = chart().map { c ->
            fun t(y: Int) = (1.6 * y + 80).toInt()
            c.copy(centerX = (c.centerX * 1.6).toInt(), widthPx = (c.widthPx * 1.6).toInt(),
                bodyTopPx = t(c.bodyTopPx), bodyBottomPx = t(c.bodyBottomPx),
                wickTopPx = t(c.wickTopPx), wickBottomPx = t(c.wickBottomPx))
        }
        val y = CandleAnchorTracker.locateMedian(anchors, moved)
        assertNotNull(y)
        val expected = (1.6 * entryY + 80).toInt()
        assertEquals(true, abs(y!! - expected) <= 6)
    }

    @Test fun semMudancaMantemY() {
        val entryY = 360
        val anchors = CandleAnchorTracker.captureAll(chart(), entryY)
        val y = CandleAnchorTracker.locateMedian(anchors, chart())
        assertNotNull(y)
        assertEquals(true, abs(y!! - entryY) <= 3)
    }
}
