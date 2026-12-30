package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpikeReversalEngineTest {
    private fun candles(closes: List<Double>): List<Candle> =
        closes.mapIndexed { i, close ->
            val open = if (i == 0) close else closes[i - 1]
            val range = 0.01
            Candle(i * 20, 8,
                when { close > open -> CandleDirection.ALTA; close < open -> CandleDirection.BAIXA; else -> CandleDirection.NEUTRO },
                open, maxOf(open, close) + range / 2, minOf(open, close) - range / 2,
                close, 0, 10, 0, 10)
        }

    @Test fun quedaBruscaGeraCompraParaSubir() {
        val base = (0..13).map { 1.0 + it * 0.001 }
        val result = SpikeReversalEngine.evaluate(candles(base + listOf(1.014, 0.970)))
        assertEquals(TradeSignal.COMPRA, result.signal)
        assertTrue(result.reason.contains("QUEDA BRUSCA"))
    }

    @Test fun altaBruscaGeraVendaParaDescer() {
        val base = (0..13).map { 1.0 + it * 0.001 }
        val result = SpikeReversalEngine.evaluate(candles(base + listOf(1.014, 1.060)))
        assertEquals(TradeSignal.VENDA, result.signal)
        assertTrue(result.reason.contains("SUBIDA BRUSCA"))
    }

    @Test fun quedaForteMasFechamentoLongeDoFundoAguarda() {
        val base = (0..13).map { 1.0 + it * 0.001 }
        val values = candles(base + listOf(1.014, 0.970)).toMutableList()
        values[values.lastIndex] = values.last().copy(close = 1.005)
        val result = SpikeReversalEngine.evaluate(values)
        assertEquals(TradeSignal.AGUARDAR, result.signal)
    }

    @Test fun subidaBruscaExigeRegiaoSuperior() {
        val base = (0..13).map { 1.0 + it * 0.001 }
        val values = candles(base + listOf(1.014, 1.060)).toMutableList()
        values[values.lastIndex] = values.last().copy(close = 1.020)
        val result = SpikeReversalEngine.evaluate(values)
        assertEquals(TradeSignal.AGUARDAR, result.signal)
    }

    @Test fun movimentoNormalNaoGeraEntrada() {
        val base = (0..15).map { 1.0 + it * 0.001 }
        val result = SpikeReversalEngine.evaluate(candles(base))
        assertEquals(TradeSignal.AGUARDAR, result.signal)
    }

    @Test fun historicoInsuficienteAguarda() {
        val result = SpikeReversalEngine.evaluate(candles((0..7).map { 1.0 + it * 0.001 }))
        assertEquals(TradeSignal.AGUARDAR, result.signal)
    }
}
