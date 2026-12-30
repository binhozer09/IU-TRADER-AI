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

    private val buy = NextMovePrediction(NextMove.SUBIR, 55, listOf("teste"), "teste")

    @Test fun aprovaBotDepoisGeraNovaPrevisaoEExpiraEmTresSegundos() {
        val cycle = SignalCycleController()
        assertNull(cycle.update(buy, candles(), 1_000L))
        assertNull(cycle.update(buy, candles(), 1_400L))
        assertNull(cycle.update(buy, candles(), 1_800L))
        assertNull(cycle.update(buy, candles(), 2_200L))
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_STARTED,
            cycle.update(buy, candles(), 2_600L)?.type
        )
        assertEquals(
            SignalCycleController.EventType.BOT_APPROVED,
            cycle.update(buy, candles(0.505), 2_800L)?.type
        )
        assertNull(cycle.update(buy, candles(0.505), 3_799L))
        val published = cycle.update(buy, candles(0.505), 3_800L)
        assertEquals(SignalCycleController.EventType.SIGNAL_PUBLISHED, published?.type)
        assertEquals(NextMove.SUBIR, published?.prediction?.direction)
        assertNull(cycle.update(buy, candles(0.505), 6_799L))
        assertEquals(
            SignalCycleController.EventType.SIGNAL_EXPIRED,
            cycle.update(buy, candles(0.505), 6_800L)?.type
        )
    }


    @Test fun sinalDeAltaQualidadeIniciaValidacaoMaisRapido() {
        val cycle = SignalCycleController()
        val strongBuy = NextMovePrediction(NextMove.SUBIR, 75, listOf("forte"), "forte")
        assertNull(cycle.update(strongBuy, candles(), 1_000L))
        assertNull(cycle.update(strongBuy, candles(), 1_300L))
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_STARTED,
            cycle.update(strongBuy, candles(), 1_700L)?.type
        )
    }

    @Test fun aceitaNoveCandlesDetectadosParaIniciarCiclo() {
        val cycle = SignalCycleController()
        repeat(4) { i -> assertNull(cycle.update(buy, candles().take(9), 1_000L + i * 400L)) }
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_STARTED,
            cycle.update(buy, candles().take(9), 2_600L)?.type
        )
    }

    @Test fun esperaNovaPrevisaoSeLeituraAtualAindaNaoTemDirecao() {
        val cycle = SignalCycleController()
        repeat(4) { i -> cycle.update(buy, candles(), 1_000L + i * 400L) }
        cycle.update(buy, candles(), 2_600L)
        val waiting = NextMovePrediction(NextMove.AGUARDAR, 0, emptyList(), "aguardar")
        assertEquals(
            SignalCycleController.EventType.BOT_APPROVED,
            cycle.update(waiting, candles(0.505), 2_800L)?.type
        )
        assertNull(cycle.update(waiting, candles(0.505), 3_800L))
        assertEquals(
            SignalCycleController.EventType.VALIDATED_WITHOUT_SIGNAL,
            cycle.update(waiting, candles(0.505), 6_800L)?.type
        )
    }

    @Test fun naoPublicaDirecaoOpostaAQueFoiAprovada() {
        val cycle = SignalCycleController()
        repeat(4) { i -> assertNull(cycle.update(buy, candles(), 1_000L + i * 400L)) }
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_STARTED,
            cycle.update(buy, candles(), 2_600L)?.type
        )
        assertEquals(
            SignalCycleController.EventType.BOT_APPROVED,
            cycle.update(buy, candles(0.505), 2_800L)?.type
        )
        val sell = NextMovePrediction(NextMove.DESCER, 72, listOf("oposto"), "oposto")
        assertEquals(
            SignalCycleController.EventType.VALIDATED_WITHOUT_SIGNAL,
            cycle.update(sell, candles(0.505), 3_800L)?.type
        )
    }

    @Test fun cancelaCandidatoQueNaoConfirmaDentroDoPrazo() {
        val cycle = SignalCycleController(validationTimeoutMs = 2_000L)
        repeat(4) { i -> cycle.update(buy, candles(), 1_000L + i * 400L) }
        cycle.update(buy, candles(), 2_600L)
        assertEquals(
            SignalCycleController.EventType.CANDIDATE_TIMED_OUT,
            cycle.update(buy, candles(), 4_600L)?.type
        )
    }
}
