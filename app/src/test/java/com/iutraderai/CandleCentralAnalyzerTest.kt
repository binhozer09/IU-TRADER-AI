package com.iutraderai

import com.iutraderai.analysis.Candle
import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.CandleCentralAnalyzer
import com.iutraderai.analysis.NextMove
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CandleCentralAnalyzerTest {
    private fun candle(i: Int, base: Double, up: Boolean): Candle {
        val open = base
        val close = if (up) base + 0.05 else base - 0.05
        return Candle(100 + i * 40, 24,
            if (up) CandleDirection.ALTA else CandleDirection.BAIXA,
            open, maxOf(open, close) + 0.02, minOf(open, close) - 0.02, close,
            0, 10, 0, 20)
    }

    @Test fun consolidaImpulsoCompradorEmUmaLeitura() {
        val candles = (0..19).map { candle(it, 0.20 + it * 0.03, true) }
        val result = CandleCentralAnalyzer.analyze(candles)
        assertEquals(NextMove.SUBIR, result.direction)
        assertTrue(result.score > 0.16)
        assertTrue(result.strength in 1..100)
    }

    @Test fun consolidaImpulsoVendedorEmUmaLeitura() {
        val candles = (0..19).map { candle(it, 0.80 - it * 0.03, false) }
        val result = CandleCentralAnalyzer.analyze(candles)
        assertEquals(NextMove.DESCER, result.direction)
        assertTrue(result.score < -0.16)
    }

    @Test fun dadosInsuficientesNaoForcamDirecao() {
        val candles = (0..4).map { candle(it, 0.30 + it * 0.01, true) }
        assertEquals(NextMove.AGUARDAR, CandleCentralAnalyzer.analyze(candles).direction)
    }
}
