package com.iutraderai

import com.iutraderai.analysis.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignalCycleControllerTest {
    private fun candles(lastClose: Double = 0.50): List<Candle> =
        (0 until 10).map { i ->
            val close = if (i == 9) lastClose else 0.50
            Candle(
                centerX = i * 30, widthPx = 16,
                direction = CandleDirection.NEUTRO,
                open = close, high = close + 0.01, low = close - 0.01,
                close = close, bodyTopPx = 0, bodyBottomPx = 10,
                wickTopPx = 0, wickBottomPx = 10
            )
        }

    private val buy = NextMovePrediction(NextMove.SUBIR, 70, listOf("teste"), "teste")

    @Test fun aprovaBotDepoisGeraNovaPrevisaoEExpiraEmTresSegundos() {
        val cycle = SignalCycleController()
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_STARTED,
            cycle.update(buy, candles(), 1_000L)?.type
        )
        assertNull(cycle.update(buy, candles(0.5005), 1_200L))
        assertEquals(
            SignalCycleController.EventType.BOT_APPROVED,
            cycle.update(buy, candles(0.503), 1_400L)?.type
        )
        assertNull(cycle.update(buy, candles(0.504), 2_399L))
        val published = cycle.update(buy, candles(0.504), 2_400L)
        assertEquals(SignalCycleController.EventType.SIGNAL_PUBLISHED, published?.type)
        assertEquals(NextMove.SUBIR, published?.prediction?.direction)
        assertNull(cycle.update(buy, candles(0.504), 5_399L))
        assertEquals(
            SignalCycleController.EventType.SIGNAL_EXPIRED,
            cycle.update(buy, candles(0.504), 5_400L)?.type
        )
    }

    @Test fun aceitaNoveCandlesDetectadosParaIniciarCiclo() {
        val cycle = SignalCycleController()
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_STARTED,
            cycle.update(buy, candles().take(9), 1_000L)?.type
        )
    }

    @Test fun esperaNovaPrevisaoSeLeituraAtualAindaNaoTemDirecao() {
        val cycle = SignalCycleController()
        cycle.update(buy, candles(), 1_000L)
        val waiting = NextMovePrediction(NextMove.AGUARDAR, 0, emptyList(), "aguardar")
        assertEquals(
            SignalCycleController.EventType.BOT_APPROVED,
            cycle.update(waiting, candles(0.503), 1_400L)?.type
        )
        assertNull(cycle.update(waiting, candles(0.503), 2_400L))
        assertEquals(
            SignalCycleController.EventType.VALIDATED_WITHOUT_SIGNAL,
            cycle.update(waiting, candles(0.503), 5_400L)?.type
        )
    }

    @Test fun cancelaCandidatoQueNaoConfirmaDentroDoPrazo() {
        val cycle = SignalCycleController(validationTimeoutMs = 2_000L)
        cycle.update(buy, candles(), 1_000L)
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_TIMED_OUT,
            cycle.update(buy, candles(), 3_000L)?.type
        )
    }
}
