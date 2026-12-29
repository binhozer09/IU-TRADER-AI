package com.iutraderai

import com.iutraderai.service.ScoreGate
import com.iutraderai.service.ScoreGate.Decision.COUNT_HIT
import com.iutraderai.service.ScoreGate.Decision.COUNT_MISS
import com.iutraderai.service.ScoreGate.Decision.IGNORE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreGateTest {

    @Test fun eventoSemCicloAbertoNaoConta() {
        val gate = ScoreGate()
        assertEquals(IGNORE, gate.onHit())
        assertEquals(IGNORE, gate.onMiss())
    }

    @Test fun acertoContaUmaVezSo() {
        val gate = ScoreGate()
        gate.onCycleStarted()
        assertEquals(COUNT_HIT, gate.onHit())
        assertEquals(IGNORE, gate.onHit())
    }

    @Test fun erroContaUmaVezSo() {
        val gate = ScoreGate()
        gate.onCycleStarted()
        assertEquals(COUNT_MISS, gate.onMiss())
        assertEquals(IGNORE, gate.onMiss())
    }

    @Test fun erroTardioNaoViraAcertoEmErro() {
        // Bug relatado na 1.30: bot acertou e contou como erro.
        // O primeiro desfecho confirmado trava o ciclo; erro que
        // chega depois (durante, no fim ou tardio) é ignorado.
        val gate = ScoreGate()
        gate.onCycleStarted()
        assertEquals(COUNT_HIT, gate.onHit())
        assertEquals(IGNORE, gate.onMiss())
        assertEquals(IGNORE, gate.onMiss())
    }

    @Test fun acertoTardioNaoViraErroEmAcerto() {
        val gate = ScoreGate()
        gate.onCycleStarted()
        assertEquals(COUNT_MISS, gate.onMiss())
        assertEquals(IGNORE, gate.onHit())
    }

    @Test fun novoCicloLiberaMaisUm() {
        val gate = ScoreGate()
        gate.onCycleStarted()
        assertEquals(COUNT_HIT, gate.onHit())
        assertEquals(IGNORE, gate.onMiss())
        gate.onCycleStarted()
        assertEquals(COUNT_MISS, gate.onMiss())
        assertEquals(IGNORE, gate.onHit())
        gate.onCycleStarted()
        assertEquals(COUNT_HIT, gate.onHit())
    }

    // 1.32: desfecho no fim da contagem vs linha roxa (Y=500).
    // Y de tela menor = acima da linha.
    @Test fun subirTerminaAcimaDaLinhaEAcerto() {
        assertTrue(ScoreGate.isHit(directionUp = true, entryY = 500, finalY = 480))
    }

    @Test fun subirTerminaAbaixoDaLinhaEErro() {
        assertFalse(ScoreGate.isHit(directionUp = true, entryY = 500, finalY = 520))
    }

    @Test fun descerTerminaAbaixoDaLinhaEAcerto() {
        assertTrue(ScoreGate.isHit(directionUp = false, entryY = 500, finalY = 520))
    }

    @Test fun descerTerminaAcimaDaLinhaEErro() {
        assertFalse(ScoreGate.isHit(directionUp = false, entryY = 500, finalY = 480))
    }

    @Test fun empateNaLinhaEErro() {
        assertFalse(ScoreGate.isHit(directionUp = true, entryY = 500, finalY = 500))
        assertFalse(ScoreGate.isHit(directionUp = false, entryY = 500, finalY = 500))
    }
}
