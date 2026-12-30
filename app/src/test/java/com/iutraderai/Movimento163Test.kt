package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.*
import org.junit.Test

/**
 * 1.63 (foto 30/12 18:09): gráfico subindo, tendência "Alta fraca",
 * mas "Movimento atual: DESCENDO" travado. Causa: o movimento vinha
 * da janela de 6 candles (leitura tipo tendência) com prioridade
 * sobre o tick do preço e renovando o timeout a cada quadro.
 * Movimento atual agora é só o preço agora, separado da tendência.
 * Y da tela cresce pra baixo: Y diminuindo = preço subindo = ALTA.
 */
class Movimento163Test {

    @Test fun ticksSubindoMostraSubindo() {
        val t = MovementTracker()
        var y = 500
        t.onPriceY(y, 0)
        repeat(5) { y -= 3; assertEquals(CandleDirection.ALTA, t.onPriceY(y, 100L * it)) }
    }

    @Test fun ticksDescendoMostraDescendo() {
        val t = MovementTracker()
        var y = 500
        t.onPriceY(y, 0)
        repeat(5) { y += 3; assertEquals(CandleDirection.BAIXA, t.onPriceY(y, 100L * it)) }
    }

    @Test fun inversaoTrocaRapidoSemTravar() {
        val t = MovementTracker()
        t.onPriceY(500, 0)
        assertEquals(CandleDirection.BAIXA, t.onPriceY(510, 100))
        // Preço vira e sobe: 2px já troca, não fica preso em DESCENDO.
        assertEquals(CandleDirection.ALTA, t.onPriceY(508, 200))
        assertEquals(CandleDirection.ALTA, t.onPriceY(500, 300))
        assertEquals(CandleDirection.BAIXA, t.onPriceY(502, 400))
    }

    @Test fun paradoViraSemMovimento() {
        val t = MovementTracker()
        t.onPriceY(500, 0)
        assertEquals(CandleDirection.ALTA, t.onPriceY(497, 100))
        // Mesmo Y repetido não renova o timeout.
        assertEquals(CandleDirection.ALTA, t.onPriceY(497, 1_000))
        assertEquals(CandleDirection.NEUTRO, t.onPriceY(497, 1_900))
        assertEquals(CandleDirection.NEUTRO, t.current(5_000))
    }

    @Test fun saltoDeReescalaNaoInverte() {
        val t = MovementTracker()
        t.onPriceY(500, 0)
        assertEquals(CandleDirection.ALTA, t.onPriceY(497, 100))
        // Rolagem/reescala joga a linha 100px: recentra, sem virar BAIXA.
        assertEquals(CandleDirection.ALTA, t.onPriceY(597, 200))
        assertEquals(CandleDirection.ALTA, t.onPriceY(594, 300))
    }

    @Test fun passoDoCandleSemLinhaDePreco() {
        val t = MovementTracker()
        assertEquals(CandleDirection.ALTA, t.onCandleStep(0.01, 0))
        assertEquals(CandleDirection.BAIXA, t.onCandleStep(-0.01, 100))
        assertEquals(CandleDirection.NEUTRO, t.current(2_000))
    }
}
