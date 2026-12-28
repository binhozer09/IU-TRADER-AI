package com.iutraderai

import com.iutraderai.ui.OverlayGeometry
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayGeometryTest {
    @Test
    fun janelaEmRetratoNaoSomeAoGirarParaPaisagem() {
        // Janela arrastada para baixo em retrato (951x1944), tela gira
        // para paisagem (1944x951): y tem que voltar para dentro da tela.
        val (x, y) = OverlayGeometry.clamp(600, 1600, 660, 700, 1944, 951)
        assertEquals(600, x)
        assertEquals(951 - 48, y)
    }

    @Test
    fun minimizadaCompactaMasLegivelEmPaisagem() {
        // Redmi 12 paisagem ~894dp de largura: minimizada ~36%, sem
        // cobrir o grafico e larga o bastante para as 3 linhas.
        val w = OverlayGeometry.widthDp(true, 894)
        assertEquals(321, w)
        assertEquals(true, w < 894 * 0.4)
        assertEquals(true, OverlayGeometry.widthDp(false, 894) > w)
    }

    @Test
    fun janelaDentroDaTelaNaoSeMove() {
        val (x, y) = OverlayGeometry.clamp(24, 120, 660, 700, 1944, 951)
        assertEquals(24, x)
        assertEquals(120, y)
    }
}
