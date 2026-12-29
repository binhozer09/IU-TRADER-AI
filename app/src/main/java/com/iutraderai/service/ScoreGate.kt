package com.iutraderai.service

/**
 * Placar: UM resultado final por ciclo, +1, de um lado só.
 *
 * Causa do bug "acertou e contou como erro" (1.30): a regra da 1.28
 * era "erro depois de acerto SUBSTITUI o acerto". Um evento de erro
 * tardio/espúrio (ex.: desfecho de outro candidato que começou
 * enquanto a linha estava congelada, ou timeout que chega depois do
 * fim da contagem) apagava o acerto já confirmado e contava erro.
 *
 * Regra nova (1.31):
 * - só conta evento de ciclo ABERTO (começou e ainda sem desfecho);
 * - o PRIMEIRO desfecho confirmado do ciclo é o resultado final e
 *   TRAVA o placar desse ciclo;
 * - qualquer evento depois disso — durante a contagem, no fim dela
 *   ou tardio — é ignorado: nunca vira o placar, nunca soma o
 *   outro lado, nunca desfaz o que já entrou;
 * - evento sem ciclo aberto (antes do primeiro ciclo ou vazamento
 *   entre ciclos) é ignorado;
 * - só um novo ciclo libera a próxima contagem.
 *
 * Quem aplica no placar é o CaptureService: durante os 30s o
 * resultado fica pendente e só entra quando a contagem termina;
 * se o desfecho só chega depois do fim (ex.: timeout), entra na
 * hora — mas continua sendo o primeiro e único do ciclo.
 */
class ScoreGate {

    enum class Decision { COUNT_HIT, COUNT_MISS, IGNORE }

    private var cycleOpen = false
    private var decided = false

    /** Novo ciclo começou (fora de contagem ativa): abre um placar. */
    fun onCycleStarted() {
        cycleOpen = true
        decided = false
    }

    fun onHit(): Decision {
        if (!cycleOpen || decided) return Decision.IGNORE
        decided = true
        return Decision.COUNT_HIT
    }

    fun onMiss(): Decision {
        if (!cycleOpen || decided) return Decision.IGNORE
        decided = true
        return Decision.COUNT_MISS
    }

    companion object {
        /**
         * Desfecho pela definição do usuário (1.32): decidido SÓ no
         * fim da contagem, pela posição final do preço em relação à
         * linha roxa congelada no Y da compra.
         * - comprou pra SUBIR (verde): terminou ACIMA da linha =
         *   acerto; abaixo = erro;
         * - comprou pra DESCER (vermelho): terminou ABAIXO da linha
         *   = acerto; acima = erro.
         * Y de tela cresce pra baixo: acima da linha = finalY menor
         * que entryY. Empate exato na linha não é acima nem abaixo:
         * conta como erro.
         */
        fun isHit(directionUp: Boolean, entryY: Int, finalY: Int): Boolean =
            if (directionUp) finalY < entryY else finalY > entryY
    }
}
