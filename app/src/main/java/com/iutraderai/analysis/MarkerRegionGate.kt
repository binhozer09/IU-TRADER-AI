package com.iutraderai.analysis

import kotlin.math.abs

/**
 * Linha roxa FIXA no Y da compra (1.27).
 *
 * Teste dele na 1.26: o gráfico subia e a linha ia caminhando atrás,
 * saindo do lugar da compra — as âncoras em candles arrastavam a
 * linha junto com o movimento do preço. Isso acabou: durante os 30s
 * a linha NÃO segue preço nem candle novo.
 *
 * Único reposicionamento permitido: mudança GRANDE e comprovada da
 * região/escala do gráfico (zoom ou rolagem manual dele): altura da
 * região mudando mais de [bigChangeFraction] ou topo/base deslocando
 * mais que isso, sustentado por [confirmFrames] quadros seguidos com
 * bounds consistentes. Aí o Y é recalculado pela fração guardada na
 * compra dentro da nova região, uma vez, e a nova região vira base.
 * Na dúvida, não move.
 */
class MarkerRegionGate(
    baseRegion: RectPx,
    private val fraction: Double,
    private val bigChangeFraction: Double = 0.10,
    private val confirmFrames: Int = 15
) {
    private var base: RectPx = baseRegion
    private var pending: RectPx? = null
    private var pendingCount = 0

    /** Novo Y (px de captura) se deve reposicionar neste quadro, senão null. */
    fun update(region: RectPx?): Double? {
        if (region == null || region.height <= 1 || base.height <= 1) {
            pending = null; pendingCount = 0
            return null
        }
        if (!isBigChange(region)) {
            pending = null; pendingCount = 0
            return null
        }
        val p = pending
        if (p != null && consistent(p, region)) {
            pendingCount++
            pending = region
        } else {
            pending = region; pendingCount = 1
        }
        if (pendingCount < confirmFrames) return null
        base = region
        pending = null; pendingCount = 0
        return region.top + fraction * region.height
    }

    private fun isBigChange(region: RectPx): Boolean {
        val h = base.height.toDouble()
        val heightChange = abs(region.height - base.height) / h
        val topShift = abs(region.top - base.top) / h
        val bottomShift = abs(region.bottom - base.bottom) / h
        return heightChange > bigChangeFraction ||
            topShift > bigChangeFraction ||
            bottomShift > bigChangeFraction
    }

    private fun consistent(a: RectPx, b: RectPx): Boolean {
        val tol = maxOf(4.0, base.height * 0.02)
        return abs(a.top - b.top) <= tol &&
            abs(a.bottom - b.bottom) <= tol &&
            abs(a.height - b.height) <= tol
    }
}
