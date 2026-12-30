package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test

/**
 * 1.62 (fotos 30/12 17:47-17:48): "SEM MOVIMENTO" com preço/candles
 * se mexendo e "Baixa moderada" com o trecho visível subindo. O
 * limiar antigo (6% da faixa inteira) nunca era atingido por candle
 * pequeno depois de histórico grande.
 */
class Movimento162Test {

    private fun serie(fechamentos: List<Double>): List<Candle> =
        fechamentos.mapIndexed { i, c ->
            val o = if (i == 0) c else fechamentos[i - 1]
            Candle(i * 40, 20, when {
                c > o -> CandleDirection.ALTA
                c < o -> CandleDirection.BAIXA
                else -> CandleDirection.NEUTRO
            }, o, maxOf(o, c) + 0.002, minOf(o, c) - 0.002, c, 0, 10, 0, 10)
        }

    @Test fun subidaPequenaAposHistoricoGrandeSubindo() {
        // Cai de 0,90 a 0,20 (faixa enorme) e sobe só 0,005/candle.
        val closes = (0..14).map { 0.90 - it * 0.05 } +
            (1..6).map { 0.20 + it * 0.005 }
        assertEquals(CandleDirection.ALTA,
            MovementDirection.fromCandles(serie(closes)))
    }

    @Test fun descidaPequenaAposHistoricoGrandeDescendo() {
        val closes = (0..14).map { 0.10 + it * 0.05 } +
            (1..6).map { 0.80 - it * 0.005 }
        assertEquals(CandleDirection.BAIXA,
            MovementDirection.fromCandles(serie(closes)))
    }

    @Test fun paradoSemMovimento() {
        val flat = serie(List(20) { 0.50 })
        assertEquals(CandleDirection.NEUTRO,
            MovementDirection.fromCandles(flat))
        // Jitter de detecção de 0,001 não vira direção.
        val jitter = serie((0 until 20).map { 0.50 + if (it % 2 == 0) 0.001 else -0.001 })
        assertEquals(CandleDirection.NEUTRO,
            MovementDirection.fromCandles(jitter))
    }

    @Test fun tendenciaExibidaNaoInverteNoTrechoSubindo() {
        // Histórico caindo e trecho recente subindo claro: a trava
        // descritiva não deixa score negativo (era "Baixa moderada").
        val closes = (0..11).map { 0.85 - it * 0.04 } +
            (1..9).map { 0.41 + it * 0.02 }
        assertTrue(AnalysisEngine.guardAgainstVisibleMove(serie(closes), -0.45) > 0)
        val descida = (0..11).map { 0.15 + it * 0.04 } +
            (1..9).map { 0.59 - it * 0.02 }
        assertTrue(AnalysisEngine.guardAgainstVisibleMove(serie(descida), 0.45) < 0)
    }
}
