package com.iutraderai.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Serviço opt-in do Android para a futura ação de toque em CALL/PUT.
 * Nenhuma ordem é enviada apenas por ativar esta permissão.
 * A execução continuará condicionada ao interruptor Compra Automática
 * da janela flutuante e à identificação inequívoca do botão da plataforma.
 */
class TradeAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // A leitura/decisão do gráfico permanece no CaptureService.
        // Não executar toques automaticamente nesta etapa de autorização.
    }

    override fun onInterrupt() = Unit
}