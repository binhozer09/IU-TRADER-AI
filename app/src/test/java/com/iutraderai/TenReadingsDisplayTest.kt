package com.iutraderai

import com.iutraderai.analysis.Candle
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.TenReadingsDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TenReadingsDisplayTest {
    private fun candle(i: Int, base: Double, up: Boolean): Candle {
        val open = base
        val close = if (up) base + 0.05 else base - 0.05
        return Candle(100 + i * 40, 24,
            if (up) CandleDirection.ALTA else CandleDirection.BAIXA,
            open, maxOf(open, close) + 0.02, minOf(open, close) - 0.02, close,
            0, 10, 0, 20)
    }

    @Test fun linhaCurtaComAsDezLeituras() {
        val candles = (0..19).map { candle(it, 0.20 + it * 0.03, true) }
        val text = TenReadingsDisplay.describe(candles)
        assertTrue(text.startsWith("Leituras:"))
        assertTrue(text.contains("rec↑"))
        assertTrue(text.contains("form↑"))
        assertTrue(text.contains("T/F↑"))
        assertTrue(text.contains("corpo"))
        assertTrue(text.contains("pavio"))
        assertTrue(text.contains("seq"))
        assertTrue(text.contains("RSI"))
        assertTrue(text.contains("faixa"))
        assertTrue(text.contains("acel"))
        assertTrue("linha mínima, sem texto enorme", text.length < 140)
        assertTrue("uma linha só", !text.contains("\n"))
    }

    @Test fun poucosCandlesAguarda() {
        assertEquals("Leituras: aguardando candles",
            TenReadingsDisplay.describe(listOf(candle(0, 0.5, true))))
    }
}
