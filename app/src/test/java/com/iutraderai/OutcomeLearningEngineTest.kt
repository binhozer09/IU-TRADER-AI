package com.iutraderai

import com.iutraderai.analysis.NextMove
import com.iutraderai.analysis.OutcomeLearningEngine
import com.iutraderai.analysis.OutcomeLearningSample
import com.iutraderai.analysis.OutcomeLearningSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutcomeLearningEngineTest {
    private fun snapshot(direction: NextMove = NextMove.SUBIR) =
        OutcomeLearningSnapshot(direction, 0.72, 0.68, 0.74, 0.61, 0.55, 82, 0.86)

    @Test fun naoAjustaAntesDaAmostraMinima() {
        val history = (1..4).map {
            OutcomeLearningSample(snapshot(), true)
        }
        assertEquals(0.0, OutcomeLearningEngine.adjustment(snapshot(), history), 0.0001)
    }

    @Test fun aprendeComAcertosEmContextoParecido() {
        val history = (1..8).map {
            OutcomeLearningSample(snapshot(), true)
        }
        assertTrue(OutcomeLearningEngine.adjustment(snapshot(), history) > 0.0)
    }

    @Test fun aprendeComErrosEmContextoParecido() {
        val history = (1..8).map {
            OutcomeLearningSample(snapshot(), false)
        }
        assertTrue(OutcomeLearningEngine.adjustment(snapshot(), history) < 0.0)
    }

    @Test fun acertosDeDescidaReforcamScoreNegativo() {
        val current = snapshot(NextMove.DESCER)
        val history = (1..8).map { OutcomeLearningSample(current, true) }
        assertTrue(OutcomeLearningEngine.adjustment(current, history) < 0.0)
    }

    @Test fun errosDeDescidaNaoSaoAprendidosComoAcertosDeSubida() {
        val current = snapshot(NextMove.DESCER)
        val history = (1..8).map { OutcomeLearningSample(current, false) }
        assertTrue(OutcomeLearningEngine.adjustment(current, history) > 0.0)
    }

    @Test fun naoMisturaHistoricoDeDirecoesOpostas() {
        val history = (1..8).map {
            OutcomeLearningSample(snapshot(NextMove.DESCER), false)
        }
        assertEquals(0.0, OutcomeLearningEngine.adjustment(snapshot(NextMove.SUBIR), history), 0.0001)
    }

    @Test fun memoriaMantemSomenteAsAmostrasMaisRecentes() {
        val history = (1..OutcomeLearningEngine.MAX_SAMPLES).map {
            OutcomeLearningSample(snapshot(), true)
        }
        val updated = OutcomeLearningEngine.append(history, snapshot(), false)
        assertEquals(OutcomeLearningEngine.MAX_SAMPLES, updated.size)
        assertEquals(false, updated.last().wasCorrect)
    }
}
