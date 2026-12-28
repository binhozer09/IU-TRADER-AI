package com.iutraderai.analysis

/** Retângulo em pixels da imagem capturada. */
data class RectPx(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

enum class CandleDirection { ALTA, BAIXA, NEUTRO }

/**
 * Candle estimado a partir dos pixels. Preços são unidades normalizadas da
 * região do gráfico (0 = base da região, 1 = topo), nunca cotações reais.
 */
data class Candle(
    val centerX: Int,
    val widthPx: Int,
    val direction: CandleDirection,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val bodyTopPx: Int,
    val bodyBottomPx: Int,
    val wickTopPx: Int,
    val wickBottomPx: Int
)

data class DetectionResult(
    val candles: List<Candle>,
    val chartRegion: RectPx?,
    val coloredColumns: Int,
    val analyzedPixels: Long,
    val rejectedGroups: Int,
    val rejectionReasons: List<String>
)

enum class Trend { ALTA, BAIXA, LATERAL, INSUFICIENTE }

/** Sinal técnico confirmado por confluência; não garante movimento futuro. */
enum class TradeSignal { AGUARDAR, COMPRA, VENDA }

data class IndicatorSet(
    val smaFast: Double?,
    val smaSlow: Double?,
    val emaFast: Double?,
    val emaSlow: Double?,
    val rsi: Double?,
    val macd: Double?,
    val macdSignal: Double?,
    val macdHistogram: Double?,
    val support: Double?,
    val resistance: Double?,
    val fibLevels: List<Double>,
    val breakout: String?,
    val consolidation: Boolean,
    val confluence: List<String>
)

/** Leitura descritiva. Não contém sinal de entrada nem recomendação. */
enum class TrendStrength { FRACA, MODERADA, FORTE, INDEFINIDA }

data class ConfluenceVotes(val alta: Int, val baixa: Int, val lateral: Int) {
    val total get() = alta + baixa + lateral
    fun describe() = "confluência descritiva: $alta alta / $baixa baixa / $lateral lateral"
}

data class Reading(
    val timestampMs: Long,
    val candleCount: Int,
    val trend: Trend,
    val provisional: Boolean,
    val indicators: IndicatorSet?,
    val summary: String,
    val strength: TrendStrength = TrendStrength.INDEFINIDA,
    val confluenceVotes: ConfluenceVotes? = null,
    val score: Double = 0.0,
    val signal: TradeSignal = TradeSignal.AGUARDAR
)

data class BacktestResult(
    val samples: Int,
    val trendFollowedNext: Int,
    val trendReversedNext: Int,
    val lateralSamples: Int,
    val note: String
)
