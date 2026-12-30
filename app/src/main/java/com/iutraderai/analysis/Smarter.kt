package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Nível acima do expert (1.5), só por dentro, sem campo novo na tela:
 * - memória entre quadros: os FATORES são suavizados no tempo (EMA),
 *   não só o veredito final, então um quadro estranho não vira a leitura;
 * - duas escalas: janela inteira e candles recentes avaliados separados
 *   e combinados; se discordam, a leitura encolhe e a confiança cai;
 * - exaustão/rejeição em suporte/resistência como fator interno
 *   (ver Expert.exhaustionScore);
 * - confiança calibrada pelo histórico recente de estabilidade da
 *   própria leitura.
 * Descritivo apenas: sem aviso de comprar/vender, sem previsão.
 */
class FactorMemory(private val alpha: Double = 0.45) {
    private val smoothed = mutableMapOf<String, Double>()

    @Synchronized fun reset() = smoothed.clear()

    /** Suaviza cada fator com o valor dos quadros anteriores. */
    @Synchronized fun smooth(factors: Map<String, Double>): Map<String, Double> {
        val out = linkedMapOf<String, Double>()
        for ((k, v) in factors) {
            val prev = smoothed[k]
            // Virada forte de sinal: memória antiga não segura a leitura
            // na direção anterior (gráfico caindo lido como alta, 30/12).
            val a = if (prev != null && prev * v < 0 && abs(v) >= 0.35) 0.85 else alpha
            val s = if (prev == null) v else prev + a * (v - prev)
            smoothed[k] = s
            out[k] = s.coerceIn(-1.0, 1.0)
        }
        return out
    }
}

data class SmarterResult(
    val score: Double,
    val confidence: Double,
    val fullScore: Double,
    val recentScore: Double?,
    val scalesAgree: Boolean,
    val stability: Double,
    val exhaustion: Double
) {
    fun logLine(): String =
        "smarter escalaInteira=${"%.3f".format(fullScore)} " +
        "escalaRecente=${recentScore?.let { "%.3f".format(it) } ?: "n/a"} " +
        "escalasConcordam=$scalesAgree exaustao=${"%.2f".format(exhaustion)} " +
        "estabilidadeHistorico=${"%.2f".format(stability)} " +
        "scoreFinal=${"%.3f".format(score)} confiancaCalibrada=${"%.2f".format(confidence)}"
}

class SmarterAnalyzer {
    private val memory = FactorMemory()
    private val stability = ReadingStability()

    @Synchronized fun reset() { memory.reset(); stability.reset() }

    /**
     * Combina a avaliação da janela inteira com a dos candles recentes,
     * com memória temporal dos fatores e confiança calibrada pelo
     * histórico de estabilidade desta sessão de leitura.
     */
    @Synchronized fun combine(full: ExpertAssessment,
                              recent: ExpertAssessment?): SmarterResult {
        val smoothed = memory.smooth(full.factors)
        var num = 0.0; var den = 0.0
        for ((k, v) in smoothed) {
            val w = full.weights[k] ?: continue
            num += v * w; den += w
        }
        var fullScore = if (den == 0.0) full.score else num / den
        if (full.regime == MarketRegime.LATERAL) fullScore *= 0.45
        fullScore = fullScore.coerceIn(-1.0, 1.0)

        val recentScore = recent?.score
        val agree = recentScore == null ||
            (fullScore >= 0 && recentScore >= 0) || (fullScore < 0 && recentScore < 0)
        var score = when {
            recentScore == null -> fullScore
            agree -> 0.55 * fullScore + 0.45 * recentScore
            // Escalas discordando: a inteira manda mais e o total encolhe.
            else -> (0.70 * fullScore + 0.30 * recentScore) * 0.8
        }.coerceIn(-1.0, 1.0)

        var confidence = if (recent == null) full.confidence
            else 0.6 * full.confidence + 0.4 * recent.confidence
        if (!agree) confidence *= 0.85

        // Calibração pelo histórico: leitura que vem estável sustenta a
        // confiança; leitura flipando derruba.
        val trend = when {
            score > 0.18 -> Trend.ALTA
            score < -0.18 -> Trend.BAIXA
            else -> Trend.LATERAL
        }
        val stab = stability.record(trend, score)
        confidence = (confidence * (0.72 + 0.38 * stab)).coerceIn(0.05, 0.96)

        return SmarterResult(score, confidence, fullScore, recentScore,
            agree, stab, full.factors["exaustao"] ?: 0.0)
    }
}

object TwoScale {
    /** Combinação sem memória (testes/backtest): mesmas regras de escala. */
    fun combineStateless(full: ExpertAssessment,
                         recent: ExpertAssessment?): SmarterResult =
        SmarterAnalyzer().combine(full, recent)

    fun recentOf(candles: List<Candle>): ExpertAssessment? =
        if (candles.size >= 14) Expert.assess(candles.takeLast(12)) else null

    fun exhaustionOf(candles: List<Candle>): Double = Expert.exhaustionScore(candles)

    /** Discordância de escala encolhe a pontuação (uso em testes). */
    fun shrinkOnDisagreement(full: Double, recent: Double): Double =
        if ((full >= 0) == (recent >= 0)) 0.55 * full + 0.45 * recent
        else (0.70 * full + 0.30 * recent) * 0.8

    fun absScore(score: Double): Double = abs(score)
}
