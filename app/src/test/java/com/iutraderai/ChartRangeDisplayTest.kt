package com.iutraderai

import com.iutraderai.analysis.Candle
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.ChartRangeDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartRangeDisplayTest {
    private fun candle(i: Int, low: Double, high: Double, close: Double): Candle =
        Candle(100 + i * 40, 24, CandleDirection.ALTA,
            close, high, low, close, 0, 10, 0, 20)

    @Test fun mostraMaximaMinimaEPosicaoAtual() {
        val candles = listOf(
            candle(0, 0.10, 0.40, 0.35),
            candle(1, 0.20, 0.90, 0.80),
            candle(2, 0.30, 0.85, 0.82)
        )
        val text = ChartRangeDisplay.describe(candles)
        assertEquals(
            "Quadro: máx 90% mín 10% • preço 90% perto máx • ampl 80%",
            text
        )
        assertTrue("uma linha só", !text.contains("\n"))
    }

    @Test fun poucosCandlesAguarda() {
        assertEquals("Quadro: aguardando",
            ChartRangeDisplay.describe(listOf(candle(0, 0.4, 0.6, 0.5))))
    }
}
