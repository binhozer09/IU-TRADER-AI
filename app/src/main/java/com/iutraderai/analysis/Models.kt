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
    /** Confiança da leitura 0..1 (qualidade/concordância; não é acerto futuro). */
    val confidence: Double = 0.0,
    /** Regime interno do gráfico; só vai para o log, não é campo na tela. */
    val regime: MarketRegime? = null,
    /** Fatores/pesos internos do motor expert, para o log de diagnóstico. */
    val expertLog: String = "",
    /** 1.7: candle em formação, fora da leitura principal (detalhe/log). */
    val forming: FormingInfo? = null,
    /** 1.7: toques/rejeições em suporte e resistência (descritivo). */
    val levelTouches: LevelTouches? = null,
    /** 1.7: candles duplicados/fantasma descartados neste quadro. */
    val duplicatesRemoved: Int = 0,
    /** 1.7: extras descritivos (pavio, corpo, RSI, faixa, sequência). */
    val extras: DescriptiveExtras? = null,
    /** Fatores individuais do Expert para interpretação direta pelo preditor. */
    val expertFactors: Map<String, Double> = emptyMap(),
    val expertWeights: Map<String, Double> = emptyMap()
) {
    /** Linha de detalhe existente: em formação + toques nos níveis. */
    fun detailLine(): String {
        val parts = mutableListOf<String>()
        forming?.let { parts += it.describe() }
        levelTouches?.describe()?.let { parts += it }
        extras?.notes()?.let { parts += it }
        return parts.joinToString("; ")
    }
}

data class BacktestResult(
    val samples: Int,
    val trendFollowedNext: Int,
    val trendReversedNext: Int,
    val lateralSamples: Int,
    val note: String
)
