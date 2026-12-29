package com.iutraderai

import com.iutraderai.analysis.Candle
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.DetailedTrendDisplay
import org.junit.Assert.assertEquals
import org.junit.Test

class DetailedTrendDisplayTest {
    private fun candle(i: Int, base: Double, up: Boolean): Candle {
        val open = base
        val close = if (up) base + 0.05 else base - 0.05
        return Candle(100 + i * 40, 24,
            if (up) CandleDirection.ALTA else CandleDirection.BAIXA,
            open, maxOf(open, close) + 0.02, minOf(open, close) - 0.02, close,
            0, 10, 0, 20)
    }

    @Test fun altaComFormandoSubindo() {
        val candles = (0..9).map { candle(it, 0.30 + it * 0.04, true) }
        val text = DetailedTrendDisplay.describe(candles)
        assertEquals(true, text.contains("fech↑"))
        assertEquals(true, text.contains("form↑"))
        assertEquals(true, text.contains("T/F↑"))
        assertEquals(true, text.contains("forte"))
        assertEquals(true, !text.contains("\n") && text.length < 40)
    }

    @Test fun poucosCandlesAguarda() {
        assertEquals("Detalhe: aguardando",
            DetailedTrendDisplay.describe(listOf(candle(0, 0.5, true))))
    }
}
