package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test

/**
 * Regressão do print de 2026-12-28 (2460x1080): janela expandida
 * cobrindo metade esquerda, candles largos/espaçados de timeframe
 * curto visíveis à direita, botões CALL/PUT sólidos — resultado era
 * 0 candles válidos, 6 segmentos rejeitados, AGUARDANDO LEITURA.
 * E do sintoma seguinte: preço bem embaixo / queda forte sem leitura.
 */
class DetectionWideTest {

    private val green = (0xFF shl 24) or (0x00 shl 16) or (0xC8 shl 8) or 0x40
    private val red = (0xFF shl 24) or (0xE0 shl 16) or (0x20 shl 8) or 0x20
    private val bg = (0xFF shl 24) or (0x0D shl 16) or (0x19 shl 8) or 0x33

    private fun rect(px: IntArray, w: Int, l: Int, t: Int, r: Int, b: Int, color: Int) {
        for (y in t until b) for (x in l until r) px[y * w + x] = color
    }

    private fun candle(px: IntArray, w: Int, cx: Int, halfW: Int,
                       top: Int, bottom: Int, color: Int, wick: Int = 26) {
        for (y in (top - wick)..(bottom + wick)) px[y * w + cx] = color
        rect(px, w, cx - halfW, top, cx + halfW, bottom + 1, color)
    }

    /** Plataforma como no print: abas, barra %, botões CALL/PUT. */
    private fun platform(w: Int, h: Int): IntArray {
        val px = IntArray(w * h) { bg }
        // Ícones das abas no topo.
        for (i in 0 until 4) rect(px, w, 240 + i * 330, 34, 300 + i * 330, 84,
            if (i % 2 == 0) red else green)
        // Barra vertical de % à esquerda (verde embaixo, vermelha em cima).
        rect(px, w, 117, 150, 150, 560, red)
        rect(px, w, 117, 560, 150, 970, green)
        // Botões sólidos CALL/PUT à direita.
        rect(px, w, 2140, 450, 2430, 655, green)
        rect(px, w, 2140, 675, 2430, 880, red)
        return px
    }

    @Test fun printJanelaCobrindoMetadeCandlesLargosEspacados() {
        val w = 2460; val h = 1080
        val px = platform(w, h)
        // Candles largos (44px) e espaçados (passo 95, vão 51) no gráfico
        // inteiro; a janela cobre a metade esquerda.
        var price = 700
        val tops = listOf(560, 500, 620, 660, 600, 430, 380, 470, 520, 450, 400, 460, 420, 500, 440, 480, 430)
        for (i in tops.indices) {
            val cx = 260 + i * 95
            val up = i % 3 != 2
            val top = tops[i]
            val bodyH = when (i % 4) { 0 -> 150; 1 -> 90; 2 -> 14; else -> 210 }
            candle(px, w, cx, 22, top, top + bodyH, if (up) green else red)
            price = top
        }
        val overlay = RectPx(170, 120, 1150, 970)
        rect(px, w, overlay.left, overlay.top, overlay.right, overlay.bottom, bg)
        val det = CandleDetector.detect(px, w, h, listOf(overlay))
        println("print: candles=${det.candles.size} regiao=${det.chartRegion} " +
            "colunas=${det.coloredColumns} rejeitados=${det.rejectedGroups} motivos=${det.rejectionReasons}")
        assertTrue("esperava >=6 candles visíveis à direita, veio ${det.candles.size}",
            det.candles.size >= 6)
        assertTrue("nenhum candle dentro da janela",
            det.candles.none { it.centerX in overlay.left until overlay.right })
        assertTrue("botões CALL/PUT não viram candle",
            det.candles.none { it.centerX >= 2140 })
        val reading = AnalysisEngine.analyze(det.candles)
        println("leitura: ${reading.trend} provisoria=${reading.provisional} confianca=${reading.confidence}")
        assertTrue(reading.trend != Trend.INSUFICIENTE)
        if (det.candles.size < 8) {
            assertTrue("poucos candles = provisória", reading.provisional)
            assertTrue("confiança baixa: ${reading.confidence}", reading.confidence <= 0.44)
        }
    }

    @Test fun quedaFortePrecoEmbaixoGeraLeitura() {
        val w = 2460; val h = 1080
        val px = platform(w, h)
        // Queda forte: candles vermelhos grandes e sólidos descendo até
        // a parte inferior da região; janela cobrindo a esquerda.
        for (i in 0 until 14) {
            val cx = 760 + i * 92
            val top = 240 + i * 42
            val bodyH = 300 + (i % 3) * 90
            candle(px, w, cx, 23, top, minOf(top + bodyH, 990), red, wick = 10)
        }
        val overlay = RectPx(170, 120, 1150, 970)
        rect(px, w, overlay.left, overlay.top, overlay.right, overlay.bottom, bg)
        val det = CandleDetector.detect(px, w, h, listOf(overlay))
        println("queda: candles=${det.candles.size} regiao=${det.chartRegion} rejeitados=${det.rejectedGroups}")
        assertTrue("esperava >=5 candles da queda, veio ${det.candles.size}",
            det.candles.size >= 5)
        assertTrue("região acompanha o preço embaixo",
            det.chartRegion!!.bottom > h * 0.80)
        val reading = AnalysisEngine.analyze(det.candles)
        println("leitura queda: ${reading.trend} score=${reading.score}")
        assertTrue(reading.trend != Trend.INSUFICIENTE)
    }

    @Test fun subidaFortePrecoEmCimaGeraLeitura() {
        val w = 2460; val h = 1080
        val px = platform(w, h)
        for (i in 0 until 14) {
            val cx = 760 + i * 92
            val bottom = 860 - i * 42
            val bodyH = 300 + (i % 3) * 90
            candle(px, w, cx, 23, maxOf(bottom - bodyH, 130), bottom, green, wick = 10)
        }
        val overlay = RectPx(170, 120, 1150, 970)
        rect(px, w, overlay.left, overlay.top, overlay.right, overlay.bottom, bg)
        val det = CandleDetector.detect(px, w, h, listOf(overlay))
        println("subida: candles=${det.candles.size} regiao=${det.chartRegion} rejeitados=${det.rejectedGroups}")
        assertTrue("esperava >=5 candles da subida, veio ${det.candles.size}",
            det.candles.size >= 5)
        assertTrue("região acompanha o preço em cima",
            det.chartRegion!!.top < h * 0.25)
        val reading = AnalysisEngine.analyze(det.candles)
        assertTrue(reading.trend != Trend.INSUFICIENTE)
    }

    private fun serie(fechamentos: List<Double>): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 90, 44, when { c > o -> CandleDirection.ALTA; c < o -> CandleDirection.BAIXA; else -> CandleDirection.NEUTRO },
                o, maxOf(o, c) + 0.01, minOf(o, c) - 0.01, c, 0, 10, 0, 10)
        }

    @Test fun poucosCandlesLeituraProvisoriaConfiancaBaixa() {
        val quatro = AnalysisEngine.analyze(serie(listOf(0.60, 0.55, 0.50, 0.44)))
        assertTrue(quatro.trend != Trend.INSUFICIENTE)
        assertTrue(quatro.provisional)
        assertTrue("confiança baixa: ${quatro.confidence}", quatro.confidence <= 0.44)

        val seis = AnalysisEngine.analyze(serie(listOf(0.70, 0.64, 0.60, 0.53, 0.48, 0.42)))
        assertTrue(seis.trend != Trend.INSUFICIENTE)
        assertTrue("6 candles ainda é provisória", seis.provisional)
        assertTrue("confiança baixa: ${seis.confidence}", seis.confidence <= 0.44)

        val dois = AnalysisEngine.analyze(serie(listOf(0.55, 0.48)))
        assertEquals(Trend.LATERAL, dois.trend)
        assertTrue(dois.provisional)
        assertTrue(dois.confidence <= 0.44)

        val zero = AnalysisEngine.analyze(emptyList())
        assertEquals(Trend.INSUFICIENTE, zero.trend)
    }

    @Test fun faixaFinaDaLinhaRoxaNaoZeraCandles() {
        // Regressão 1.22/1.23: a faixa de exclusão da linha roxa cobre a
        // largura do gráfico; rejeitar candle por centro nela zerava a
        // leitura (neutro/aguardando) enquanto a linha estava na tela.
        val w = 1600; val h = 800
        val px = IntArray(w * h) { bg }
        val tops = listOf(300, 260, 340, 380, 320, 240, 280, 360, 300, 260, 320, 280)
        for (i in tops.indices) {
            val cx = 200 + i * 100
            candle(px, w, cx, 20, tops[i], tops[i] + 120, if (i % 3 != 2) green else red)
        }
        val band = RectPx(100, 386, 1500, 414) // faixa fina, largura toda
        val det = CandleDetector.detect(px, w, h, listOf(band))
        println("faixa fina: candles=${det.candles.size} regiao=${det.chartRegion}")
        assertTrue("faixa fina não pode zerar candles, veio ${det.candles.size}",
            det.candles.size >= 9)
    }
}
