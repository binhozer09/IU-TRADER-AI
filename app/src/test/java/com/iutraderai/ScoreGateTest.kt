package com.iutraderai

import com.iutraderai.service.ScoreGate
import com.iutraderai.service.ScoreGate.Decision.COUNT_HIT
import com.iutraderai.service.ScoreGate.Decision.COUNT_MISS
import com.iutraderai.service.ScoreGate.Decision.IGNORE
import org.junit.Assert.assertEquals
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
}
