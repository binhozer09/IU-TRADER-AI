package com.iutraderai.service

/**
 * Idempotência do placar: um único resultado, de um lado só, por ciclo.
 *
 * Num ciclo que erra chegavam dois eventos (aprovação + erro) e os
 * dois contavam: +1 acerto E +1 erro ao mesmo tempo (e placar
 * pulando de 14 pra 16). Regras:
 * - primeiro resultado do ciclo conta, +1, de um lado só;
 * - duplicado do mesmo lado: ignorado;
 * - erro depois de acerto no mesmo ciclo: o erro é o desfecho e
 *   SUBSTITUI o acerto (nunca os dois);
 * - acerto depois de erro: ignorado (erro já é o desfecho);
 * - só um novo ciclo libera a próxima contagem.
 */
class ScoreGate {

    enum class Decision { COUNT_HIT, COUNT_MISS, REPLACE_HIT_WITH_MISS, IGNORE }

    private var claimedHit = false
    private var claimedMiss = false

    /** Novo ciclo começou (fora de contagem ativa): libera um placar. */
    fun onCycleStarted() {
        claimedHit = false
        claimedMiss = false
    }

    fun onHit(): Decision {
        if (claimedHit || claimedMiss) return Decision.IGNORE
        claimedHit = true
        return Decision.COUNT_HIT
    }

    fun onMiss(): Decision {
        if (claimedMiss) return Decision.IGNORE
        claimedMiss = true
        return if (claimedHit) Decision.REPLACE_HIT_WITH_MISS else Decision.COUNT_MISS
    }
}
