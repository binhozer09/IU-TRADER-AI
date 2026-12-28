package com.iutraderai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TechnicalAnalysisEngineTest {
    private fun sample(count:Int):List<TechnicalAnalysisEngine.Candle>{
        var price=5000.0
        return (0 until count).map{i->
            val move=if(i%5==4)-0.3 else 0.7
            val next=price+move
            val c=TechnicalAnalysisEngine.Candle(price,maxOf(price,next)+.15,minOf(price,next)-.15,
                next,next>=price,kotlin.math.abs(next-price),.15,.15)
            price=next;c
        }
    }
    @Test fun insufficientHistoryWaits(){
        val r=TechnicalAnalysisEngine.analyze(sample(TechnicalAnalysisEngine.MIN_CANDLES-1))
        assertEquals("AGUARDANDO",r.signal)
        assertEquals("Dados insuficientes",r.confirmation)
    }
    @Test fun validHistoryHasFiniteIndicators(){
        val r=TechnicalAnalysisEngine.analyze(sample(80))
        assertTrue(r.rsi.isFinite()&&r.rsi in 0.0..100.0)
        assertTrue(r.macd.isFinite()&&r.sma9.isFinite()&&r.sma21.isFinite())
        assertTrue(r.score in 0..100)
    }
    @Test fun malformedOhlcIsRejected(){
        val data=sample(80).toMutableList()
        data[40]=TechnicalAnalysisEngine.Candle(10.0,9.0,8.0,11.0,true,1.0,0.0,0.0)
        val r=TechnicalAnalysisEngine.analyze(data)
        assertEquals("AGUARDANDO",r.signal)
        assertEquals("Candles inválidos",r.confirmation)
    }

    @Test fun wideColorRunsSplitOnlyAtDensityValleys() {
        val density = IntArray(50) { i ->
            when (i % 10) {
                4, 5 -> 1
                else -> 12
            }
        }
        val parts = MarketFrameAnalyzer.splitColumnRunForCandles(
            density, 0, density.size, 10, 2
        )
        assertTrue(parts.size >= 3)
        assertTrue(parts.all { it.last - it.first + 1 <= 10 })
    }

    @Test fun uniformWideColorRunIsNotInventedAsCandles() {
        val density = IntArray(100) { 8 }
        val parts = MarketFrameAnalyzer.splitColumnRunForCandles(
            density, 0, density.size, 10, 2
        )
        assertTrue(parts.isEmpty())
    }
}
