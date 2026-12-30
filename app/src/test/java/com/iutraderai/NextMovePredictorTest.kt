package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NextMovePredictorTest {
    private fun candles(closes: List<Double>): List<Candle> =
        closes.mapIndexed { i, close ->
            val open = if (i == 0) close - 0.005 else closes[i - 1]
            val high = maxOf(open, close) + 0.006
            val low = minOf(open, close) - 0.006
            Candle(
                centerX = i * 35,
                widthPx = 18,
                direction = when {
                    close > open -> CandleDirection.ALTA
                    close < open -> CandleDirection.BAIXA
                    else -> CandleDirection.NEUTRO
                },
                open = open, high = high, low = low, close = close,
                bodyTopPx = 0, bodyBottomPx = 10, wickTopPx = 0, wickBottomPx = 10
            )
        }

    @Test fun altaConsistenteNaoViraVendaPorUmCandleEmFormacaoVermelho() {
        val rising = (0..23).map { 0.30 + it * 0.018 }
        val formingDrop = rising.last() - 0.12
        val result = NextMovePredictor.evaluate(candles(rising + formingDrop))
        assertEquals(NextMove.SUBIR, result.direction)
    }

    @Test fun candleEmFormacaoMuitoForteContraTendenciaBloqueiaEntrada() {
        val rising = (0..23).map { 0.30 + it * 0.018 }
        // Queda intravela grande: não deve ser confundida com um candle
        // fechado, mas precisa bloquear temporariamente a compra.
        val formingDrop = rising.last() - 0.35
        val result = NextMovePredictor.evaluate(candles(rising + formingDrop))
        assertEquals(NextMove.AGUARDAR, result.direction)
        assertTrue(result.reasons.any { it.contains("Candle em formação observado ao vivo") })
    }

    @Test fun tendenciaDeBaixaConsistentePodeIndicarDescer() {
        val falling = (0..25).map { 0.82 - it * 0.018 }
        val result = NextMovePredictor.evaluate(candles(falling))
        assertEquals(NextMove.DESCER, result.direction)
    }

    @Test fun rsiAltoNaoEhMotivoIsoladoParaPreverQueda() {
        val rising = (0..27).map { 0.25 + it * 0.017 }
        val data = candles(rising)
        val reading = AnalysisEngine.analyze(data)
        val result = NextMovePredictor.evaluate(data, reading)
        assertEquals(Trend.ALTA, reading.trend)
        assertEquals(NextMove.SUBIR, result.direction)
        assertTrue(result.reasons.any { it.contains("RSI") })
    }

    @Test fun hipoteseSilenciosaPodeComecarComOitoCandlesFechados() {
        val rising = (0..8).map { 0.30 + it * 0.018 }
        val result = NextMovePredictor.evaluateForCandidate(candles(rising))
        assertEquals(NextMove.SUBIR, result.direction)
    }

    @Test fun dadosInsuficientesMantemAguardar() {
        val shortSeries = candles((0..7).map { 0.40 + it * 0.01 })
        val result = NextMovePredictor.evaluate(shortSeries)
        assertEquals(NextMove.AGUARDAR, result.direction)
        assertEquals(0, result.quality)
    }
}
