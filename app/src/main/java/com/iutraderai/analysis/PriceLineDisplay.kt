package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Leitura da linha de preço da plataforma SÓ PARA EXIBIÇÃO (1.30),
 * igual ao detalhe de tendência: texto na janelinha pra ele ver a
 * linha que fica subindo/descendo descrita com precisão (direção,
 * ritmo e onde ela está no gráfico). NÃO alimenta o bot e NÃO muda
 * a tendência geral nem o movimento atual que vão pro bot — quem
 * chama só junta este texto ao detalhe exibido.
 *
 * Mede a posição da linha na tela (fração da altura da captura,
 * 0 = topo, 1 = base): preço subindo = linha andando pra cima na
 * tela = fração diminuindo. Janela de ~2s pra direção/ritmo.
 */
class PriceLineDisplay(
    private val windowMs: Long = 2_000L,
    private val keepMs: Long = 3_000L
) {
    private data class Sample(val atMs: Long, val yFraction: Double)

    private val samples = ArrayDeque<Sample>()

    fun onSample(atMs: Long, yFraction: Double) {
        if (!yFraction.isFinite()) return
        samples.addLast(Sample(atMs, yFraction.coerceIn(0.0, 1.0)))
        while (samples.size > 1 && atMs - samples.first().atMs > keepMs) {
            samples.removeFirst()
        }
    }

    fun describe(nowMs: Long): String {
        val latest = samples.lastOrNull { nowMs - it.atMs <= keepMs }
            ?: return "Linha de preço: aguardando leitura"
        // Referência: amostra mais antiga dentro da janela de ~2s.
        val ref = samples.firstOrNull { latest.atMs - it.atMs <= windowMs }
            ?: latest
        val spanMs = latest.atMs - ref.atMs
        val position = when {
            latest.yFraction < 0.33 -> "parte alta do gráfico"
            latest.yFraction < 0.66 -> "meio do gráfico"
            else -> "parte baixa do gráfico"
        }
        if (spanMs < 300L) return "Linha de preço: lendo… • $position"
        val dy = latest.yFraction - ref.yFraction
        if (abs(dy) < 0.002) return "Linha de preço: parada • $position"
        val direction = if (dy < 0) "subindo" else "descendo"
        val speedPerSec = abs(dy) / (spanMs / 1000.0)
        val rhythm = when {
            speedPerSec < 0.01 -> "ritmo lento"
            speedPerSec < 0.03 -> "ritmo moderado"
            else -> "ritmo rápido"
        }
        return "Linha de preço: $direction • $rhythm • $position"
    }
}
