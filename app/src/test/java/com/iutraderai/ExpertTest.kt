package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Motor expert interno (1.4): ponderação, regime, ruído e confiança. */
class ExpertTest {

    private fun candlesSerie(fechamentos: List<Double>, amplitude: Double = 0.01): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 40, 20, when {
                c > o -> CandleDirection.ALTA
                c < o -> CandleDirection.BAIXA
                else -> CandleDirection.NEUTRO
            }, o, maxOf(o, c) + amplitude / 2, minOf(o, c) - amplitude / 2, c, 0, 10, 0, 10)
        }

    @Test fun tendenciaForteTemRegimeEPesosDeTendencia() {
        val candles = candlesSerie((0 until 28).map { 0.25 + it * 0.018 })
        val e = Expert.assess(candles)
        println(e.logLine())
        assertEquals(MarketRegime.TENDENCIA_FORTE, e.regime)
        assertTrue("score alto: ${e.score}", e.score > 0.45)
        assertTrue(e.structure > 0)
        assertTrue(e.momentum > 0)
        // Em tendência forte, estrutura/inclinação mandam mais que RSI.
        assertTrue(e.weights["estrutura"]!! > e.weights["rsi"]!!)
        assertTrue(e.weights["inclinacao"]!! > e.weights["suporteResistencia"]!!)
        val r = AnalysisEngine.analyze(candles)
        assertEquals(Trend.ALTA, r.trend)
        assertEquals(TrendStrength.FORTE, r.strength)
        assertTrue("confiança alta: ${r.confidence}", r.confidence >= 0.6)
        assertFalse(r.summary.contains("CALL"))
        assertFalse(r.summary.contains("PUT"))
    }

    @Test fun lateralEncolheScoreEPesaSuporteResistencia() {
        val candles = candlesSerie((0 until 28).map { 0.50 + if (it % 2 == 0) 0.012 else -0.012 })
        val e = Expert.assess(candles)
        println(e.logLine())
        assertEquals(MarketRegime.LATERAL, e.regime)
        assertTrue("score encolhido: ${e.score}", abs(e.score) < 0.3)
        // Em lateral, suporte/resistência e rompimento pesam mais que inclinação.
        assertTrue(e.weights["suporteResistencia"]!! > e.weights["inclinacao"]!!)
        assertTrue(Expert.weightsFor(MarketRegime.LATERAL, setOf("rompimento", "ema"))["rompimento"]!! >
            Expert.weightsFor(MarketRegime.LATERAL, setOf("rompimento", "ema"))["ema"]!!)
        val r = AnalysisEngine.analyze(candles)
        assertEquals(Trend.LATERAL, r.trend)
        assertTrue(r.strength != TrendStrength.FORTE)
    }

    @Test fun pesosMudamConformeRegime() {
        val keys = setOf("inclinacao", "estrutura", "ema", "rsi", "suporteResistencia", "rompimento")
        val forte = Expert.weightsFor(MarketRegime.TENDENCIA_FORTE, keys)
        val lateral = Expert.weightsFor(MarketRegime.LATERAL, keys)
        val volatil = Expert.weightsFor(MarketRegime.VOLATIL, keys)
        assertTrue(forte["inclinacao"]!! > lateral["inclinacao"]!!)
        assertTrue(lateral["suporteResistencia"]!! > forte["suporteResistencia"]!!)
        assertTrue(volatil["estrutura"]!! > volatil["rsi"]!!)
    }

    @Test fun candleIsoladoContrarioNaoDerrubaLeitura() {
        // Sequência de alta com um candle de baixa isolado no meio e no fim.
        val base = (0 until 24).map { 0.30 + it * 0.016 }.toMutableList()
        val semRuido = Expert.candlePressure(candlesSerie(base))
        base[12] = base[12] - 0.02
        val comRuido = Expert.candlePressure(candlesSerie(base))
        assertTrue("pressão segue alta: $comRuido", comRuido > 0.3)
        assertTrue("ruído isolado muda pouco: $semRuido -> $comRuido",
            abs(semRuido - comRuido) < 0.35)
        val r = AnalysisEngine.analyze(candlesSerie(base))
        assertEquals(Trend.ALTA, r.trend)
    }

    @Test fun estruturaToposFundosAltaEBaixa() {
        val alta = candlesSerie(listOf(
            0.30, 0.34, 0.38, 0.35, 0.33, 0.37, 0.42, 0.46, 0.43, 0.41,
            0.45, 0.50, 0.54, 0.51, 0.49, 0.53, 0.58, 0.62, 0.59, 0.57))
        assertTrue("estrutura alta: ${Expert.structureScore(alta)}",
            Expert.structureScore(alta) > 0.15)
        val baixa = candlesSerie(listOf(
            0.70, 0.66, 0.62, 0.65, 0.67, 0.63, 0.58, 0.54, 0.57, 0.59,
            0.55, 0.50, 0.46, 0.49, 0.51, 0.47, 0.42, 0.38, 0.41, 0.43))
        assertTrue("estrutura baixa: ${Expert.structureScore(baixa)}",
            Expert.structureScore(baixa) < -0.15)
    }

    @Test fun confiancaCalibradaPorDadosEConcordancia() {
        val poucos = Expert.confidence(4, 0.9, MarketRegime.TENDENCIA, 0.01, 0.6)
        val muitos = Expert.confidence(28, 0.9, MarketRegime.TENDENCIA, 0.01, 0.6)
        val discordante = Expert.confidence(28, 0.2, MarketRegime.TENDENCIA, 0.01, 0.6)
        val volatil = Expert.confidence(28, 0.9, MarketRegime.VOLATIL, 0.06, 0.6)
        assertTrue(muitos > poucos)
        assertTrue(muitos > discordante)
        assertTrue(muitos > volatil)
        assertTrue(poucos <= 0.42)
        assertTrue(muitos <= 0.96)
    }

    @Test fun estabilidadeEntreQuadros() {
        val st = ReadingStability()
        var s = 0.0
        repeat(8) { s = st.record(Trend.ALTA, 0.6) }
        assertTrue("estável: $s", s > 0.85)
        val flip = ReadingStability()
        var f = 0.0
        repeat(8) { f = flip.record(if (it % 2 == 0) Trend.ALTA else Trend.BAIXA,
            if (it % 2 == 0) 0.6 else -0.6) }
        assertTrue("flipando é instável: $f", f < 0.55)
    }

    @Test fun estabilizadorAdaptativoExigeMaisEmLateral() {
        // Lateral: 3 quadros opostos não bastam; precisa de 5.
        val st = TrendStabilizer()
        assertEquals(Trend.ALTA, st.next(Trend.ALTA, 0.5, MarketRegime.LATERAL, 0.5))
        repeat(4) {
            assertEquals(Trend.ALTA, st.next(Trend.BAIXA, -0.5, MarketRegime.LATERAL, 0.5))
        }
        assertEquals(Trend.BAIXA, st.next(Trend.BAIXA, -0.5, MarketRegime.LATERAL, 0.5))
        // Forte e consistente: 2 quadros trocam, mas 1 isolado nunca.
        val rapido = TrendStabilizer()
        assertEquals(Trend.ALTA, rapido.next(Trend.ALTA, 0.8, MarketRegime.TENDENCIA_FORTE, 0.8))
        assertEquals(Trend.ALTA, rapido.next(Trend.BAIXA, -0.8, MarketRegime.TENDENCIA_FORTE, 0.8))
        assertEquals(Trend.BAIXA, rapido.next(Trend.BAIXA, -0.8, MarketRegime.TENDENCIA_FORTE, 0.8))
    }

    @Test fun confluenciaIncluiEstruturaEMomentoSemRemoverVotos() {
        val candles = candlesSerie((0 until 28).map { 0.25 + it * 0.018 })
        val semExpert = Descriptive.votes(candles)
        val comExpert = Descriptive.votes(candles, Expert.assess(candles))
        assertTrue(comExpert.total >= semExpert.total)
        assertTrue(comExpert.alta > comExpert.baixa)
    }

    @Test fun logExpertTrazFatoresEPesos() {
        val r = AnalysisEngine.analyze(candlesSerie((0 until 24).map { 0.3 + it * 0.015 }))
        assertTrue(r.expertLog.contains("regime="))
        assertTrue(r.expertLog.contains("fatores=["))
        assertTrue(r.expertLog.contains("pesos=["))
        assertTrue(r.expertLog.contains("confiancaLeitura="))
        assertNotNull(r.regime)
    }
}
