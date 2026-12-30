package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test

/** Bug foto 30/12 15:30: gráfico caindo, janela dizia Alta/SUBINDO. */
class TendenciaDescidaTest {

    private fun serie(fechamentos: List<Double>): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 40, 20, when {
                c > o -> CandleDirection.ALTA
                c < o -> CandleDirection.BAIXA
                else -> CandleDirection.NEUTRO
            }, o, maxOf(o, c) + 0.005, minOf(o, c) - 0.005, c, 0, 10, 0, 10)
        }

    @Test fun serieDescendenteResultaBaixaEDescendo() {
        // Sobe um pouco, depois cai forte até o fim (como na foto).
        val closes = (0 until 10).map { 0.55 + it * 0.01 } +
            (1..18).map { 0.64 - it * 0.022 }
        val candles = serie(closes)
        val r = AnalysisEngine.analyze(candles)
        assertEquals("score=${r.score}", Trend.BAIXA, r.trend)
        assertTrue(r.score < 0)
        assertEquals(CandleDirection.BAIXA, MovementDirection.fromCandles(candles))
    }

    @Test fun memoriaNaoSeguraAltaAntigaNaDescida() {
        val smarter = SmarterAnalyzer()
        val alta = serie((0 until 28).map { 0.25 + it * 0.018 })
        repeat(6) { AnalysisEngine.analyze(alta, smarter = smarter) }
        val descida = serie((0 until 28).map { 0.78 - it * 0.020 })
        var r = AnalysisEngine.analyze(descida, smarter = smarter)
        repeat(3) { r = AnalysisEngine.analyze(descida, smarter = smarter) }
        assertEquals("score=${r.score}", Trend.BAIXA, r.trend)
    }

    @Test fun travaNaoInverteScoreEmMovimentoClaro() {
        val descida = serie((0 until 20).map { 0.75 - it * 0.025 })
        assertTrue(AnalysisEngine.guardAgainstVisibleMove(descida, 0.45) < 0)
        val subida = serie((0 until 20).map { 0.25 + it * 0.025 })
        assertTrue(AnalysisEngine.guardAgainstVisibleMove(subida, -0.45) > 0)
        assertEquals(CandleDirection.ALTA, MovementDirection.fromCandles(subida))
    }
}
