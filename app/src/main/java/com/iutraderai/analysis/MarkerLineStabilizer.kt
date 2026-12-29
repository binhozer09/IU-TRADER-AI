package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.sign

/**
 * Estabilidade da linha roxa (1.26): ela só se move quando o gráfico
 * muda de posição/zoom DE VERDADE. Ruído de detecção e o preço
 * subindo/descendo não movem a linha (antes ela subia e descia
 * sozinha durante a contagem).
 *
 * Regras:
 * - Zona morta de [deadbandPx]: alvo dentro dela = linha parada.
 * - Confirmação: o alvo precisa ficar fora da zona morta, do mesmo
 *   lado e consistente, por [confirmFrames] quadros seguidos antes
 *   de a linha começar a mover.
 * - Movimento suave: no máximo [maxStepPx] por quadro, sem salto.
 * - Sem vai-e-vem: depois de mover num sentido, inverter exige nova
 *   confirmação completa.
 */
class MarkerLineStabilizer(
    startY: Double,
    private val deadbandPx: Double = 6.0,
    private val confirmFrames: Int = 4,
    private val maxStepPx: Double = 6.0
) {
    var currentY: Double = startY
        private set
    private var pendingDirection = 0
    private var pendingTarget = startY
    private var pendingCount = 0
    private var confirmedDirection = 0

    /** Retorna o novo Y se a linha deve mover neste quadro, senão null. */
    fun update(targetY: Double): Double? {
        val delta = targetY - currentY
        if (abs(delta) <= deadbandPx) {
            pendingDirection = 0; pendingCount = 0; confirmedDirection = 0
            return null
        }
        val dir = sign(delta).toInt()
        if (dir == confirmedDirection) {
            return stepToward(targetY)
        }
        if (dir == pendingDirection && abs(targetY - pendingTarget) <= 10.0) {
            pendingCount++
            pendingTarget = targetY
        } else {
            pendingDirection = dir; pendingTarget = targetY; pendingCount = 1
        }
        if (pendingCount >= confirmFrames) {
            confirmedDirection = dir
            pendingDirection = 0; pendingCount = 0
            return stepToward(targetY)
        }
        return null
    }

    private fun stepToward(targetY: Double): Double? {
        val delta = targetY - currentY
        if (abs(delta) <= deadbandPx) return null
        val step = (delta * 0.35).coerceIn(-maxStepPx, maxStepPx)
        currentY += step
        return currentY
    }
}
