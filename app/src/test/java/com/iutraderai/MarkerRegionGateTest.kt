package com.iutraderai

import com.iutraderai.analysis.MarkerRegionGate
import com.iutraderai.analysis.RectPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.27: linha fixa no Y da compra; gráfico andando não arrasta. */
class MarkerRegionGateTest {
    private val base = RectPx(100, 200, 900, 700) // altura 500, fração 0.5 -> Y 450

    @Test fun graficoAndandoNaoMove() {
        val gate = MarkerRegionGate(base, 0.5)
        // Região deslizando aos poucos (preço andando): nunca move.
        repeat(60) { i ->
            val shift = (i % 7) - 3
            assertNull(gate.update(RectPx(100, 200 + shift, 900, 700 + shift)))
        }
    }

    @Test fun mudancaGrandeBreveNaoMove() {
        val gate = MarkerRegionGate(base, 0.5)
        repeat(5) { assertNull(gate.update(RectPx(100, 200, 900, 900))) }
        assertNull(gate.update(base))
    }

    @Test fun zoomGrandeSustentadoReposicionaUmaVez() {
        val gate = MarkerRegionGate(base, 0.5)
        var moved: Double? = null
        repeat(20) {
            val r = gate.update(RectPx(100, 200, 900, 900)) // altura 700
            if (r != null) moved = r
        }
        assertEquals(550.0, moved!!, 0.001) // 200 + 0.5*700
        // Depois vira base nova: mesma região não move de novo.
        repeat(20) { assertNull(gate.update(RectPx(100, 200, 900, 900))) }
    }

    @Test fun semRegiaoNaoMove() {
        val gate = MarkerRegionGate(base, 0.5)
        repeat(20) { assertNull(gate.update(null)) }
    }
}
