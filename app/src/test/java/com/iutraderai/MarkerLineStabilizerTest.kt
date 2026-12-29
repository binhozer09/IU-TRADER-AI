package com.iutraderai

import com.iutraderai.analysis.MarkerLineStabilizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Linha roxa estável: ruído/preço não movem; zoom real move suave. */
class MarkerLineStabilizerTest {
    @Test fun ruidoNaoMove() {
        val st = MarkerLineStabilizer(400.0)
        repeat(30) { i ->
            assertNull(st.update(400.0 + if (i % 2 == 0) 5.0 else -5.0))
        }
        assertEquals(400.0, st.currentY, 0.001)
    }

    @Test fun oscilacaoNaoConfirmadaNaoMove() {
        val st = MarkerLineStabilizer(400.0)
        // Alvo pulando pra cima e pra baixo: nunca confirma 4 seguidos.
        repeat(40) { i ->
            assertNull(st.update(if (i % 3 == 0) 430.0 else 370.0))
        }
        assertEquals(400.0, st.currentY, 0.001)
    }

    @Test fun mudancaRealMoveSuaveSemSalto() {
        val st = MarkerLineStabilizer(400.0)
        var last = 400.0
        var moved = false
        repeat(60) {
            val y = st.update(480.0)
            if (y != null) {
                moved = true
                assertTrue(abs(y - last) <= 6.0)
                last = y
            }
        }
        assertTrue(moved)
        assertTrue(abs(st.currentY - 480.0) <= 6.0)
    }
}
