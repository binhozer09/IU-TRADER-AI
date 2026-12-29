package com.iutraderai

import com.iutraderai.analysis.PriceLineDisplay
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceLineDisplayTest {

    @Test fun semLeituraAguarda() {
        assertTrue(PriceLineDisplay().describe(0L).contains("aguardando"))
    }

    @Test fun linhaSubindoNaTela() {
        val d = PriceLineDisplay()
        d.onSample(0L, 0.60)
        d.onSample(1_000L, 0.50)
        d.onSample(2_000L, 0.40)
        val text = d.describe(2_000L)
        assertTrue(text, text.contains("subindo"))
        assertTrue(text, text.contains("rápido"))
    }

    @Test fun linhaDescendoDevagar() {
        val d = PriceLineDisplay()
        d.onSample(0L, 0.40)
        d.onSample(2_000L, 0.41)
        val text = d.describe(2_000L)
        assertTrue(text, text.contains("descendo"))
        assertTrue(text, text.contains("lento"))
    }

    @Test fun linhaParada() {
        val d = PriceLineDisplay()
        d.onSample(0L, 0.50)
        d.onSample(2_000L, 0.5005)
        assertTrue(d.describe(2_000L).contains("parada"))
    }
}
