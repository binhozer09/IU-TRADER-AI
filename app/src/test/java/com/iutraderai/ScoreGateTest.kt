package com.iutraderai

import com.iutraderai.service.ScoreGate
import com.iutraderai.service.ScoreGate.Decision.COUNT_HIT
import com.iutraderai.service.ScoreGate.Decision.COUNT_MISS
import com.iutraderai.service.ScoreGate.Decision.IGNORE
import com.iutraderai.service.ScoreGate.Decision.REPLACE_HIT_WITH_MISS
import org.junit.Assert.assertEquals
import org.junit.Test

class ScoreGateTest {

    @Test fun acertoContaUmaVezSo() {
        val gate = ScoreGate()
        assertEquals(COUNT_HIT, gate.onHit())
        assertEquals(IGNORE, gate.onHit())
    }

    @Test fun erroContaUmaVezSo() {
        val gate = ScoreGate()
        assertEquals(COUNT_MISS, gate.onMiss())
        assertEquals(IGNORE, gate.onMiss())
    }

    @Test fun erroDepoisDeAcertoSubstituiNaoSoma() {
        // Bug relatado: errou e subiu +1 erro E +1 acerto.
        val gate = ScoreGate()
        assertEquals(COUNT_HIT, gate.onHit())
        assertEquals(REPLACE_HIT_WITH_MISS, gate.onMiss())
        assertEquals(IGNORE, gate.onMiss())
        assertEquals(IGNORE, gate.onHit())
    }

    @Test fun acertoDepoisDeErroNaoConta() {
        val gate = ScoreGate()
        assertEquals(COUNT_MISS, gate.onMiss())
        assertEquals(IGNORE, gate.onHit())
    }

    @Test fun novoCicloLiberaMaisUm() {
        val gate = ScoreGate()
        assertEquals(COUNT_MISS, gate.onMiss())
        gate.onCycleStarted()
        assertEquals(COUNT_HIT, gate.onHit())
        assertEquals(REPLACE_HIT_WITH_MISS, gate.onMiss())
        gate.onCycleStarted()
        assertEquals(COUNT_MISS, gate.onMiss())
    }
}
