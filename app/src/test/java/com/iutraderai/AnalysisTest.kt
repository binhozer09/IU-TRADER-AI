package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class AnalysisTest {

    private val green = (0xFF shl 24) or (0x00 shl 16) or (0xC8 shl 8) or 0x40
    private val red = (0xFF shl 24) or (0xE0 shl 16) or (0x20 shl 8) or 0x20
    private val bg = (0xFF shl 24) or (0x10 shl 16) or (0x14 shl 8) or 0x20

    /** Gráfico sintético em PAISAGEM (1280x720), fundo escuro, 24 candles. */
    private fun syntheticLandscape(overlay: RectPx? = null): Triple<IntArray, Int, Int> {
        val w = 1280; val h = 720
        val px = IntArray(w * h) { bg }
        // Barra superior de UI e botões grandes embaixo (não são candles).
        for (y in 0 until 46) for (x in 0 until w) px[y * w + x] = red
        for (y in h - 70 until h - 10) {
            for (x in 60 until 560) px[y * w + x] = green
            for (x in 700 until 1200) px[y * w + x] = red
        }
        var price = 430
        for (i in 0 until 24) {
            val up = i % 3 != 2
            val cx = 90 + i * 46
            val bodyH = 46 + (i % 4) * 12
            val top = if (up) price - bodyH else price
            val bottom = if (up) price else price + bodyH
            val color = if (up) green else red
            // pavio fino
            for (y in top - 22..bottom + 22) px[y * w + cx] = color
            // corpo
            for (y in top..bottom) for (x in cx - 11..cx + 11) px[y * w + x] = color
            price = if (up) top + 14 else bottom - 10
            price = price.coerceIn(150, 560)
        }
        if (overlay != null) {
            // Janela flutuante com texto/botões coloridos por cima do gráfico.
            for (y in overlay.top until overlay.bottom)
                for (x in overlay.left until overlay.right)
                    px[y * w + x] = if ((x + y) % 7 == 0) green else bg
        }
        return Triple(px, w, h)
    }

    @Test fun detectaVariosCandlesSeparadosEmPaisagem() {
        val (px, w, h) = syntheticLandscape()
        val det = CandleDetector.detect(px, w, h)
        println("candles=${det.candles.size} colunas=${det.coloredColumns} regiao=${det.chartRegion} rejeitados=${det.rejectedGroups}")
        assertTrue("esperava >=18 candles separados, veio ${det.candles.size}", det.candles.size >= 18)
        assertTrue(det.candles.count { it.direction == CandleDirection.ALTA } >= 8)
        assertTrue(det.candles.count { it.direction == CandleDirection.BAIXA } >= 4)
        assertNotNull(det.chartRegion)
        assertTrue("região deve excluir barra de UI do topo", det.chartRegion!!.top >= 46)
    }

    /** Dimensões reais do print em paisagem: 1944x951 (não 951x1944). */
    @Test fun paisagem1944x951DetectaMuitosCandles() {
        val w = 1944; val h = 951
        val px = IntArray(w * h) { bg }
        var price = 560
        for (i in 0 until 36) {
            val up = i % 3 != 2
            val cx = 120 + i * 48
            val bodyH = 60 + (i % 4) * 16
            val top = if (up) price - bodyH else price
            val bottom = if (up) price else price + bodyH
            val color = if (up) green else red
            for (y in top - 26..bottom + 26) px[y * w + cx] = color
            for (y in top..bottom) for (x in cx - 12..cx + 12) px[y * w + x] = color
            price = (if (up) top + 18 else bottom - 12).coerceIn(180, 720)
        }
        val det = CandleDetector.detect(px, w, h)
        println("1944x951: candles=${det.candles.size} colunas=${det.coloredColumns} regiao=${det.chartRegion}")
        assertTrue("esperava >=28 candles, veio ${det.candles.size}", det.candles.size >= 28)
        assertNotNull(det.chartRegion)
        assertTrue("região tem que ser paisagem (largura>altura)",
            det.chartRegion!!.width > det.chartRegion!!.height)
        // Prévia: proporção 1944/951 ≈ 2,04 (larga), nunca retrato.
        val aspect = h.toFloat() / w
        assertTrue(aspect < 0.55f)
    }

    @Test fun janelaFlutuanteNaoEntraNaAnalise() {
        val overlay = RectPx(60, 90, 420, 330)
        val (px, w, h) = syntheticLandscape(overlay)
        val det = CandleDetector.detect(px, w, h, listOf(overlay))
        println("com overlay excluído: candles=${det.candles.size}")
        assertTrue(det.candles.size >= 12)
        assertTrue("nenhum candle pode nascer dentro da janela",
            det.candles.none { it.centerX in overlay.left until overlay.right &&
                it.bodyTopPx in overlay.top until overlay.bottom })
    }

    @Test fun classificacaoAltaBaixaEohlc() {
        val (px, w, h) = syntheticLandscape()
        val det = CandleDetector.detect(px, w, h)
        for (c in det.candles) {
            assertTrue(c.high >= maxOf(c.open, c.close) - 0.001)
            assertTrue(c.low <= minOf(c.open, c.close) + 0.001)
            if (c.direction == CandleDirection.ALTA) assertTrue(c.close >= c.open)
            if (c.direction == CandleDirection.BAIXA) assertTrue(c.close <= c.open)
        }
    }

    @Test fun indicadoresConhecidos() {
        val closes = (1..40).map { it.toDouble() }
        assertEquals(38.0, Indicators.sma(closes, 5)!!, 0.001)
        assertNotNull(Indicators.ema(closes, 10))
        assertEquals(100.0, Indicators.rsi(closes)!!, 0.001)
        val macd = Indicators.macd(closes)
        assertNotNull(macd)
        assertTrue(macd!!.macd > 0)
        assertNull(Indicators.rsi(listOf(1.0, 2.0)))
        assertNull(Indicators.macd(listOf(1.0, 2.0, 3.0)))
    }

    @Test fun tendenciaELeituraInsuficiente() {
        val few = AnalysisEngine.analyze(emptyList())
        assertEquals(Trend.INSUFICIENTE, few.trend)
        assertTrue(few.summary.contains("LEITURA INSUFICIENTE"))
        val (px, w, h) = syntheticLandscape()
        val det = CandleDetector.detect(px, w, h)
        val reading = AnalysisEngine.analyze(det.candles)
        assertFalse(reading.provisional)
        assertNotNull(reading.indicators)
        assertFalse(reading.summary.contains("CALL"))
        assertFalse(reading.summary.contains("PUT"))
    }

    @Test fun historicoEBacktesting() {
        val hist = ReadingHistory(3)
        repeat(5) { hist.add(AnalysisEngine.analyze(emptyList(), it.toLong())) }
        assertEquals(3, hist.size())
        val (px, w, h) = syntheticLandscape()
        val candles = CandleDetector.detect(px, w, h).candles
        val bt = Backtester.run(candles, window = 8, horizon = 2)
        println("backtest: $bt")
        assertTrue(bt.samples > 0)
        assertEquals(bt.samples, bt.trendFollowedNext + bt.trendReversedNext + bt.lateralSamples)
        val insufficient = Backtester.run(candles.take(4))
        assertEquals(0, insufficient.samples)
    }

    @Test fun bufferInvalidoEhRejeitado() {
        val errors = mutableListOf<String>()
        val small = ByteBuffer.allocate(100)
        assertNull(FrameBuffer.toArgb(small, 1280, 720, 4, 5120, onError = { errors += it }))
        assertTrue(errors.isNotEmpty())
        errors.clear()
        assertNull(FrameBuffer.toArgb(ByteBuffer.allocate(1280 * 720 * 4), 1280, 720, 4, 100, onError = { errors += it }))
        assertTrue(errors.any { it.contains("rowStride") })
        errors.clear()
        assertNull(FrameBuffer.toArgb(ByteBuffer.allocate(10), 0, 720, 4, 0, onError = { errors += it }))
        assertTrue(errors.isNotEmpty())
    }

    @Test fun bufferPaisagemSemInverterDimensoes() {
        val w = 1280; val h = 720; val rowStride = w * 4 + 64 // padding por linha
        val buf = ByteBuffer.allocate(rowStride * h)
        // pixel verde no canto inferior direito
        val off = (h - 1) * rowStride + (w - 1) * 4
        buf.put(off, 0); buf.put(off + 1, 200.toByte()); buf.put(off + 2, 64); buf.put(off + 3, 255.toByte())
        val frame = FrameBuffer.toArgb(buf, w, h, 4, rowStride)!!
        assertEquals(w, frame.width); assertEquals(h, frame.height)
        assertTrue(CandleDetector.isGreen(frame.pixels[(h - 1) * w + (w - 1)]))
    }

    @Test fun falhaDeCapturaSemCandlesNaoInventa() {
        val px = IntArray(800 * 400) { bg }
        val det = CandleDetector.detect(px, 800, 400)
        assertTrue(det.candles.isEmpty())
        val reading = AnalysisEngine.analyze(det.candles)
        assertEquals(Trend.INSUFICIENTE, reading.trend)
    }

    private fun candlesSerie(fechamentos: List<Double>): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 40, 20, when { c > o -> CandleDirection.ALTA; c < o -> CandleDirection.BAIXA; else -> CandleDirection.NEUTRO },
                o, maxOf(o, c) + 0.005, minOf(o, c) - 0.005, c, 0, 10, 0, 10)
        }

    @Test fun forcaEConfluenciaAltaForte() {
        val candles = candlesSerie((0 until 24).map { 0.30 + it * 0.02 })
        val r = AnalysisEngine.analyze(candles)
        assertEquals(Trend.ALTA, r.trend)
        assertEquals(TrendStrength.FORTE, r.strength)
        assertNotNull(r.confluenceVotes)
        assertTrue("maioria alta: ${r.confluenceVotes}", r.confluenceVotes!!.alta > r.confluenceVotes!!.baixa)
        assertTrue(r.summary.contains("onfluência descritiva"))
    }

    @Test fun forcaEConfluenciaBaixaForte() {
        val candles = candlesSerie((0 until 24).map { 0.76 - it * 0.02 })
        val r = AnalysisEngine.analyze(candles)
        assertEquals(Trend.BAIXA, r.trend)
        assertEquals(TrendStrength.FORTE, r.strength)
        assertTrue(r.confluenceVotes!!.baixa > r.confluenceVotes!!.alta)
    }

    @Test fun serieDivididaNaoViraForte() {
        val candles = candlesSerie((0 until 24).map { 0.50 + if (it % 2 == 0) 0.01 else -0.01 })
        val r = AnalysisEngine.analyze(candles)
        assertTrue(r.strength != TrendStrength.FORTE)
        assertTrue(kotlin.math.abs(r.score) < 0.55)
    }

    @Test fun estabilidadeNaoFlipaACadaQuadro() {
        val st = TrendStabilizer()
        assertEquals(Trend.ALTA, st.next(Trend.ALTA, 0.6))
        // Um quadro oposto isolado não troca.
        assertEquals(Trend.ALTA, st.next(Trend.BAIXA, -0.6))
        assertEquals(Trend.ALTA, st.next(Trend.ALTA, 0.6))
        // Três consecutivos opostos trocam.
        assertEquals(Trend.ALTA, st.next(Trend.BAIXA, -0.6))
        assertEquals(Trend.ALTA, st.next(Trend.BAIXA, -0.6))
        assertEquals(Trend.BAIXA, st.next(Trend.BAIXA, -0.6))
    }

    @Test fun sinaisConfirmamTendenciasFortesMesmoComRsiExtremo() {
        val alta = candlesSerie((0 until 30).map { 0.25 + it * 0.018 })
        val baixa = candlesSerie((0 until 30).map { 0.80 - it * 0.018 })
        val compra = TradeSignalEngine.evaluateDetailed(alta, AnalysisEngine.trendOf(alta))
        val venda = TradeSignalEngine.evaluateDetailed(baixa, AnalysisEngine.trendOf(baixa))
        assertEquals("Compra: ${compra.reason}", TradeSignal.COMPRA, compra.signal)
        assertEquals("Venda: ${venda.reason}", TradeSignal.VENDA, venda.signal)
    }

    @Test fun rejeitaCandleMaiorQueOPadraoDeReferencia() {
        val candleWithReferenceBody = Candle(
            centerX = 100, widthPx = 18, direction = CandleDirection.ALTA,
            open = 0.40, high = 0.90, low = 0.30, close = 0.80,
            bodyTopPx = 100, bodyBottomPx = 150,
            wickTopPx = 80, wickBottomPx = 180
        )
        // O corpo tem 51px: pavios não alteram a medida do padrão.
        assertNotNull(CandleSizePatternDetector.detectCurrent(listOf(candleWithReferenceBody)))

        val oversizedBody = candleWithReferenceBody.copy(
            bodyTopPx = 80, bodyBottomPx = 200,
            wickTopPx = 75, wickBottomPx = 205
        )
        assertNull(CandleSizePatternDetector.detectCurrent(listOf(oversizedBody)))
    }

    @Test fun somenteOCandleMaisRecentePodeGerarCorrespondencia() {
        val olderReference = Candle(
            centerX = 100, widthPx = 18, direction = CandleDirection.ALTA,
            open = 0.40, high = 0.90, low = 0.30, close = 0.80,
            bodyTopPx = 100, bodyBottomPx = 150,
            wickTopPx = 94, wickBottomPx = 156
        )
        val currentOversized = olderReference.copy(
            centerX = 200,
            bodyTopPx = 80, bodyBottomPx = 220,
            wickTopPx = 75, wickBottomPx = 225
        )
        // Um padrão antigo válido não pode autorizar entrada no candle atual gigante.
        assertNull(CandleSizePatternDetector.detectCurrent(listOf(olderReference, currentOversized)))
    }

    @Test fun aceitaSomenteTamanhoDeReferenciaComPavioProporcional() {
        val reference = Candle(
            centerX = 100, widthPx = 18, direction = CandleDirection.ALTA,
            open = 0.40, high = 0.90, low = 0.30, close = 0.80,
            bodyTopPx = 100, bodyBottomPx = 150,
            wickTopPx = 94, wickBottomPx = 156
        )
        val match = CandleSizePatternDetector.detectCurrent(listOf(reference))
        assertNotNull(match)
        assertEquals(51, match!!.heightPx)
    }

    @Test fun interpretacaoDoPadraoExigeConfluenciaDasDuasLeituras() {
        val match = CandleSizePatternDetector.Match(51, 20, CandleDirection.ALTA, TradeSignal.VENDA)
        val confirmed = CandleSizePatternDetector.interpret(match, Trend.ALTA, CandleDirection.ALTA)
        assertEquals(TradeSignal.VENDA, confirmed.signal)
        assertEquals(95, confirmed.confidence)
        val missingMovement = CandleSizePatternDetector.interpret(match, Trend.ALTA, CandleDirection.NEUTRO)
        assertEquals(TradeSignal.AGUARDAR, missingMovement.signal)
        val conflictingTrend = CandleSizePatternDetector.interpret(match, Trend.BAIXA, CandleDirection.ALTA)
        assertEquals(TradeSignal.AGUARDAR, conflictingTrend.signal)
        val noPattern = CandleSizePatternDetector.interpret(null, Trend.ALTA, CandleDirection.ALTA)
        assertEquals(TradeSignal.AGUARDAR, noPattern.signal)
    }

    @Test fun entradaSoEhLiberadaQuandoUmaNovaVelaComeca() {
        val tracker = CandleCloseTracker()
        val first = Candle(
            centerX = 100, widthPx = 19, direction = CandleDirection.ALTA,
            open = 0.40, high = 0.90, low = 0.30, close = 0.80,
            bodyTopPx = 100, bodyBottomPx = 150,
            wickTopPx = 94, wickBottomPx = 156
        )
        val firstGrowing = first.copy(bodyBottomPx = 168, wickBottomPx = 174, close = 0.84)
        val next = first.copy(centerX = 120, bodyTopPx = 110, bodyBottomPx = 178)
        assertNull(tracker.observe(first))
        assertNull(tracker.observe(firstGrowing))
        // Atingir 51px/69px durante a formação não fecha nem libera a entrada.
        assertEquals(69, firstGrowing.bodyBottomPx - firstGrowing.bodyTopPx + 1)
        val closed = tracker.observe(next)
        assertNotNull(closed)
        assertEquals(69, closed!!.bodyBottomPx - closed.bodyTopPx + 1)
        assertNull(tracker.observe(next.copy(bodyBottomPx = 190)))
    }

    @Test fun comparacaoProgressivaMantemOsProximosTamanhos() {
        val base = Candle(
            centerX = 100, widthPx = 19, direction = CandleDirection.ALTA,
            open = 0.40, high = 0.90, low = 0.30, close = 0.80,
            bodyTopPx = 100, bodyBottomPx = 120,
            wickTopPx = 94, wickBottomPx = 126
        )
        assertEquals(listOf(51, 69, 97), CandleSizePatternDetector.progressTargets(base))
        assertEquals(listOf(69, 97), CandleSizePatternDetector.progressTargets(
            base.copy(bodyBottomPx = 151)
        ))
        assertEquals(listOf(97), CandleSizePatternDetector.progressTargets(
            base.copy(bodyBottomPx = 169)
        ))
        assertTrue(CandleSizePatternDetector.progressTargets(
            base.copy(bodyBottomPx = 200)
        ).isEmpty())
    }

    @Test fun calibradorAcompanhaMudancaDeZoomPelaLarguraMediana() {
        val calibrator = CandleScaleCalibrator()
        val base = (0 until 7).map { i ->
            Candle(i * 30, 20, CandleDirection.ALTA, 0.4, 0.8, 0.3, 0.7, 100, 120, 94, 126)
        }
        assertEquals(1.0, calibrator.observe(base), 0.001)
        val zoomed = base.map { it.copy(widthPx = 30) }
        var factor = 1.0
        repeat(10) { factor = calibrator.observe(zoomed) }
        assertTrue("a escala deve acompanhar o aumento de largura: " + factor, factor > 1.4)
        assertTrue(CandleScaleCalibrator.scaledHeight(51, factor) > 70)
        calibrator.reset()
        assertEquals(1.0, calibrator.currentScale(), 0.001)
    }

    @Test fun padraoUsaAlturaCorrigidaPelaCalibracao() {
        val candle = Candle(100, 28, CandleDirection.ALTA, 0.40, 0.90, 0.30, 0.80, 100, 160, 80, 180)
        val match = CandleSizePatternDetector.detectCurrent(listOf(candle), 1.2)
        assertNotNull(match)
        assertEquals(61, match!!.heightPx)
        assertEquals(51, match.referenceHeightPx)
    }

    @Test fun leituraDivididaViraLateral() {
        val st = TrendStabilizer()
        assertEquals(Trend.LATERAL, st.next(Trend.ALTA, 0.05))
    }
}
