package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Calibragem (botão + automática) e nível acima do expert (1.5). */
class CalibrationSmarterTest {

    private fun sig(candles: Int, region: RectPx?, cols: Int, cell: Int): SceneSignature =
        SceneSignature(candles, region, cols,
            IntArray(SceneSignatures.GRID_X * SceneSignatures.GRID_Y) { cell },
            2460, 1080)

    @Test fun mudancaBruscaConfirmadaDisparaRecalibragem() {
        val d = SceneChangeDetector(cooldownMs = 8_000)
        val antes = sig(21, RectPx(200, 100, 2100, 900), 1000, 1)
        val depois = sig(38, RectPx(200, 100, 2100, 900), 1700, 2)
        assertNull(d.observe(antes, 0))          // baseline
        assertNull(d.observe(depois, 500))       // 1º quadro mudado: aguarda
        assertNotNull(d.observe(depois, 1000))   // 2º confirma: recalibra
    }

    @Test fun quadroNormalNaoRecalibra() {
        val d = SceneChangeDetector()
        val a = sig(21, RectPx(200, 100, 2100, 900), 1000, 1)
        val b = sig(22, RectPx(205, 100, 2105, 900), 1030, 1)
        assertNull(d.observe(a, 0))
        repeat(10) { assertNull(d.observe(b, 500L * (it + 1))) }
    }

    @Test fun cooldownEvitaRecalibrarTodaHora() {
        val d = SceneChangeDetector(cooldownMs = 8_000)
        val a = sig(21, RectPx(200, 100, 2100, 900), 1000, 1)
        val b = sig(40, RectPx(200, 100, 2100, 900), 1800, 2)
        d.observe(a, 0); d.observe(b, 500)
        assertNotNull(d.observe(b, 1000))
        // Mudança de volta logo em seguida: dentro do cooldown, não dispara.
        assertNull(d.observe(a, 1500))
        assertNull(d.observe(a, 2000))
    }

    @Test fun memoriaSuavizaFatorEntreQuadros() {
        val m = FactorMemory(alpha = 0.45)
        val first = m.smooth(mapOf("inclinacao" to 0.8))["inclinacao"]!!
        val spike = m.smooth(mapOf("inclinacao" to -0.8))["inclinacao"]!!
        assertEquals(0.8, first, 0.001)
        // Um quadro contrário não vira o fator de uma vez.
        assertTrue("suavizado: $spike", spike > 0.0 && spike < 0.8)
        m.reset()
        assertEquals(-0.8, m.smooth(mapOf("inclinacao" to -0.8))["inclinacao"]!!, 0.001)
    }

    private fun serie(fechamentos: List<Double>, amp: Double = 0.01): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 40, 20, when {
                c > o -> CandleDirection.ALTA
                c < o -> CandleDirection.BAIXA
                else -> CandleDirection.NEUTRO
            }, o, maxOf(o, c) + amp / 2, minOf(o, c) - amp / 2, c, 0, 10, 0, 10)
        }

    @Test fun duasEscalasDiscordandoEncolhemScoreEConfianca() {
        // Sobe forte na janela inteira, cai nos candles recentes.
        val sobe = (0 until 20).map { 0.20 + it * 0.02 }
        val cai = (1..10).map { sobe.last() - it * 0.018 }
        val candles = serie(sobe + cai)
        val full = Expert.assess(candles)
        val recent = TwoScale.recentOf(candles)
        assertNotNull(recent)
        val smart = TwoScale.combineStateless(full, recent)
        println(smart.logLine())
        if (!smart.scalesAgree) {
            assertTrue(abs(smart.score) < abs(full.score) + 0.2)
            assertTrue(smart.confidence <= full.confidence)
        }
        val r = AnalysisEngine.analyze(candles, smarter = SmarterAnalyzer())
        assertTrue(r.expertLog.contains("smarter"))
        assertFalse(r.summary.contains("CALL"))
    }

    @Test fun exaustaoPertoDaResistenciaPesaNegativo() {
        // Sobe até o topo e rejeita com pavios superiores longos.
        val base = serie((0 until 18).map { 0.30 + it * 0.02 })
        val topo = base.last().close
        val rejeicao = (0 until 6).map { i ->
            val o = topo - 0.01 * i
            Candle((18 + i) * 40, 20, CandleDirection.BAIXA,
                o, o + 0.06, o - 0.012, o - 0.008, 0, 10, 0, 10)
        }
        val candles = base + rejeicao
        val ex = Expert.exhaustionScore(candles)
        println("exaustao=$ex")
        assertTrue("exaustão negativa junto à resistência: $ex", ex < 0)
        assertTrue(Expert.assess(candles).factors.containsKey("exaustao"))
    }

    @Test fun confiancaCalibradaPeloHistoricoEstavel() {
        val candles = serie((0 until 28).map { 0.25 + it * 0.018 })
        val estavel = SmarterAnalyzer()
        var confEstavel = 0.0
        repeat(8) { confEstavel = AnalysisEngine.analyze(candles, smarter = estavel).confidence }
        val flipando = SmarterAnalyzer()
        val invertidos = serie((0 until 28).map { 0.75 - it * 0.018 })
        var confFlip = 0.0
        repeat(8) { i ->
            confFlip = AnalysisEngine.analyze(
                if (i % 2 == 0) candles else invertidos, smarter = flipando).confidence
        }
        println("confEstavel=$confEstavel confFlip=$confFlip")
        assertTrue(confEstavel > confFlip)
    }
}
