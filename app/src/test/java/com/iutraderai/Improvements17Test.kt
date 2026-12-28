package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Melhorias da 1.7: em formação, toques nos níveis, consistência,
 *  duplicados, zoom/escala e força suavizada. Sem sinal de entrada. */
class Improvements17Test {

    private fun serie(fechamentos: List<Double>, amp: Double = 0.01): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 40, 20, when {
                c > o -> CandleDirection.ALTA
                c < o -> CandleDirection.BAIXA
                else -> CandleDirection.NEUTRO
            }, o, maxOf(o, c) + amp / 2, minOf(o, c) - amp / 2, c, 0, 10, 0, 10)
        }

    @Test fun candleEmFormacaoNaoViraTendencia() {
        // Fechados subindo forte; o último (em formação) despenca.
        val fechados = (0 until 24).map { 0.30 + it * 0.02 }
        val candles = serie(fechados + listOf(fechados.last() - 0.25))
        val r = AnalysisEngine.analyze(candles)
        assertEquals(Trend.ALTA, r.trend)
        assertEquals(24, r.candleCount) // leitura só com os fechados
        assertNotNull(r.forming)
        assertEquals(CandleDirection.BAIXA, r.forming!!.direction)
        assertTrue(r.summary.contains("em formação"))
        assertTrue(r.detailLine().contains("fora da leitura principal"))
        assertFalse(r.summary.contains("CALL"))
        assertFalse(r.summary.contains("PUT"))
    }

    @Test fun poucosCandlesNaoSeparaEmFormacao() {
        val (closed, forming) = ClosedCandles.split(serie(listOf(0.5, 0.48, 0.46)))
        assertEquals(3, closed.size)
        assertNull(forming)
    }

    @Test fun toquesNaResistenciaComRejeicaoEPerdaDeForca() {
        // Preço bate 3x no topo (0.80) e rejeita; corpos junto ao topo
        // encolhem a cada visita.
        val candles = mutableListOf<Candle>()
        var x = 0
        fun add(o: Double, h: Double, l: Double, c: Double) {
            candles += Candle(x * 40, 20, when {
                c > o -> CandleDirection.ALTA
                c < o -> CandleDirection.BAIXA
                else -> CandleDirection.NEUTRO
            }, o, h, l, c, 0, 10, 0, 10); x++
        }
        // base longe do topo
        repeat(6) { add(0.40 + it * 0.02, 0.43 + it * 0.02, 0.39 + it * 0.02, 0.42 + it * 0.02) }
        // 1ª visita: corpo grande até o topo, rejeita
        add(0.62, 0.80, 0.61, 0.78); add(0.78, 0.79, 0.66, 0.68)
        repeat(3) { add(0.60, 0.62, 0.58, 0.59) }
        // 2ª visita: corpo menor
        add(0.70, 0.80, 0.69, 0.76); add(0.76, 0.77, 0.68, 0.70)
        repeat(3) { add(0.62, 0.64, 0.60, 0.61) }
        // 3ª visita: corpo bem pequeno junto ao topo
        add(0.74, 0.80, 0.73, 0.755); add(0.755, 0.76, 0.70, 0.72)
        repeat(3) { add(0.66, 0.68, 0.64, 0.65) }

        val t = LevelTouchCounter.count(candles)
        println(t.logLine() + " " + t.describe())
        assertTrue("toques resistência=${t.resistanceTouches}", t.resistanceTouches >= 3)
        assertTrue("rejeições=${t.resistanceRejections}", t.resistanceRejections >= 2)
        assertTrue("perda de força na resistência", t.resistanceWeakening)
        assertTrue(t.describe()!!.contains("resistência tocada"))
        assertTrue(t.describe()!!.contains("perda de força"))
    }

    @Test fun consistenciaRegistraDirecaoNosCandlesSeguintes() {
        val tracker = ConsistencyTracker(horizon = 3)
        // Leitura de alta no índice 0; 3 candles depois fechou acima.
        tracker.observe(Trend.ALTA, 0, 0.50)
        tracker.observe(Trend.ALTA, 0, 0.50) // quadro repetido: não duplica
        tracker.observe(Trend.ALTA, 1, 0.52)
        tracker.observe(Trend.BAIXA, 2, 0.54)
        tracker.observe(Trend.BAIXA, 3, 0.56) // avalia a 1ª: continuou
        assertEquals(1, tracker.evaluated)
        assertEquals(1, tracker.continued)
        // Leitura de baixa do índice 2; no índice 5 fechou acima: não continuou.
        tracker.observe(Trend.LATERAL, 4, 0.57)
        tracker.observe(Trend.LATERAL, 5, 0.58)
        // Avalia indices 0, 1 (alta, continuou) e 2 (baixa, nao continuou).
        assertEquals(3, tracker.evaluated)
        assertEquals(2, tracker.continued)
        assertEquals(1, tracker.notContinued)
        val line = tracker.summaryLine()
        println(line)
        assertTrue(line.contains("direcaoContinuou=2"))
        assertTrue(line.contains("nao e promessa de acerto"))
        assertFalse(line.contains("%"))
    }

    @Test fun sequenciaDetectaCandleFechadoSemContarRepetido() {
        val seq = CandleSequenceTracker()
        val base = serie((0 until 12).map { 0.30 + it * 0.02 })
        assertEquals(0, seq.observe(base))
        assertEquals(0, seq.observe(base)) // mesmo quadro: nada fechou
        // Gráfico rolou 1 candle: sequência deslocada + candle novo.
        val rolado = serie((1 until 13).map { 0.30 + it * 0.02 })
        assertEquals(1, seq.observe(rolado))
        assertEquals(1L, seq.closedIndex)
        assertEquals(0, seq.observe(rolado))
    }

    @Test fun duplicadoFantasmaDescartado() {
        val candles = serie((0 until 16).map { 0.30 + it * 0.02 }).toMutableList()
        val original = candles[7]
        candles.add(8, original.copy(centerX = original.centerX + 2))
        val (deduped, removed) = CandleDedup.dedupe(candles)
        assertEquals(1, removed)
        assertEquals(16, deduped.size)
        val r = AnalysisEngine.analyze(candles)
        assertEquals(1, r.duplicatesRemoved)
        assertEquals(Trend.ALTA, r.trend)
    }

    @Test fun zoomMudancaDeEscalaRecalibra() {
        fun sig(width: Double, spacing: Double) = SceneSignature(
            24, RectPx(100, 80, 2200, 950), 900,
            IntArray(SceneSignatures.GRID_X * SceneSignatures.GRID_Y) { 1 },
            2460, 1080, width, spacing)
        val d = SceneChangeDetector(cooldownMs = 8_000)
        assertNull(d.observe(sig(20.0, 46.0), 0))       // baseline
        assertNull(d.observe(sig(34.0, 78.0), 500))     // zoom: aguarda confirmação
        val reason = d.observe(sig(34.0, 78.0), 1000)   // confirma: recalibra
        assertNotNull(reason)
        assertTrue(reason!!.contains("zoom/escala"))
        // Escala igual não recalibra.
        val d2 = SceneChangeDetector()
        d2.observe(sig(20.0, 46.0), 0)
        repeat(6) { assertNull(d2.observe(sig(21.0, 47.0), 500L * (it + 1))) }
    }

    @Test fun forcaSuavizadaSemAtrasarTrocaReal() {
        val s = StrengthSmoother()
        assertEquals(TrendStrength.FORTE, s.next(0.70, Trend.ALTA))
        // Jitter pequeno não derruba o rótulo de uma vez.
        val jitter = s.next(0.42, Trend.ALTA)
        assertTrue("jitter=$jitter", jitter == TrendStrength.FORTE ||
            jitter == TrendStrength.MODERADA)
        // Troca real (salto/inversão forte) reflete na hora.
        assertEquals(TrendStrength.FORTE, s.next(-0.70, Trend.BAIXA))
        assertTrue(abs(-0.70) > 0.5)
    }

    @Test fun rejeicaoPorPavioLongo() {
        // Candles de alta com pavio superior enorme: rejeição da região.
        val candles = (0 until 14).map { i ->
            val o = 0.40 + i * 0.01
            Candle(i * 40, 20, CandleDirection.ALTA,
                o, o + 0.09, o - 0.005, o + 0.015, 0, 10, 0, 10)
        }
        val e = DescriptiveExtrasAnalyzer.analyze(candles)
        println(e.logLine())
        assertTrue("rejeições por pavio=${e.wickRejections}", e.wickRejections >= 2)
        assertTrue(e.lastWickRejection)
        assertTrue(e.notes().any { it.contains("rejeição por pavio") })
    }

    @Test fun forcaDoCorpoCrescendoEDiminuindo() {
        val crescendo = serie(listOf(0.40, 0.41, 0.42, 0.43, 0.45, 0.48, 0.52, 0.57))
        assertEquals(true, DescriptiveExtrasAnalyzer.analyze(crescendo).bodiesGrowing)
        val diminuindo = serie(listOf(0.40, 0.46, 0.51, 0.55, 0.58, 0.60, 0.61, 0.615))
        assertEquals(false, DescriptiveExtrasAnalyzer.analyze(diminuindo).bodiesGrowing)
        val e = DescriptiveExtrasAnalyzer.analyze(crescendo)
        assertTrue(e.avgBodyRatio > 0.5)
        assertTrue(e.notes().any { it.contains("corpos") })
    }

    @Test fun divergenciaDescritivaPrecoXRsi() {
        // Sobe forte (RSI alto), corrige, depois faz topo maior subindo
        // devagar (RSI menor): divergência descritiva no topo.
        val sobeForte = (0 until 12).map { 0.30 + it * 0.03 }        // até 0.63
        val corrige = listOf(0.60, 0.57, 0.55, 0.54, 0.54, 0.55)
        val sobeDevagar = listOf(0.56, 0.57, 0.58, 0.59, 0.60, 0.61,
            0.62, 0.63, 0.64, 0.65, 0.66, 0.67)                        // topo maior
        val candles = serie(sobeForte + corrige + sobeDevagar)
        val e = DescriptiveExtrasAnalyzer.analyze(candles)
        println(e.logLine())
        assertNotNull("esperava divergência, veio ${e.rsiDivergence}", e.rsiDivergence)
        assertTrue(e.rsiDivergence!!.contains("divergência descritiva"))
        assertFalse(e.rsiDivergence!!.contains("CALL"))
    }

    @Test fun posicaoNaFaixaEDistanciaDosNiveis() {
        val candles = serie((0 until 20).map { 0.30 + it * 0.02 }) // 0.30..0.68
        val e = DescriptiveExtrasAnalyzer.analyze(candles)
        println(e.logLine())
        assertNotNull(e.rangePositionPct)
        assertTrue("posição=${e.rangePositionPct}", e.rangePositionPct!! >= 90)
        assertNotNull(e.distToResistanceMoves)
        assertNotNull(e.distToSupportMoves)
        assertTrue(e.distToResistanceMoves!! < e.distToSupportMoves!!)
        assertTrue(e.notes().any { it.contains("da faixa recente") })
        assertTrue(e.notes().any { it.contains("movimentos médios") })
    }

    @Test fun sequenciaAtualLongaDescritiva() {
        val candles = serie((0 until 16).map { 0.70 - it * 0.015 })
        val e = DescriptiveExtrasAnalyzer.analyze(candles)
        assertEquals(15, e.streak)
        assertEquals(CandleDirection.BAIXA, e.streakDirection)
        assertTrue(e.notes().any { it.contains("sequência longa") })
        // Sequência curta não vira aviso de longa.
        val curta = serie(listOf(0.50, 0.51, 0.50, 0.51, 0.52))
        assertTrue(DescriptiveExtrasAnalyzer.analyze(curta).streak < 5)
    }
}
