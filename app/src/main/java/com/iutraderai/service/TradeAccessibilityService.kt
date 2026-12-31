package com.iutraderai.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent

/**
 * Serviço opt-in do Android para a futura ação de toque em CALL/PUT.
 * Configuração mínima: somente gesto. Não lê conteúdo de janelas,
 * não recupera janelas e não escuta eventos de conteúdo.
 * Nenhuma ordem é enviada apenas por ativar esta permissão.
 * A execução continuará condicionada ao interruptor Compra Automática
 * da janela flutuante e à identificação inequívoca do botão da plataforma.
 */
class TradeAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        // Reforça o mínimo em tempo de execução: nenhum evento, nenhuma
        // flag de leitura de janela; só a capacidade de gesto declarada
        // no XML (canPerformGestures) permanece.
        serviceInfo = serviceInfo?.apply {
            eventTypes = 0
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = 0
            notificationTimeout = 0
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // A leitura/decisão do gráfico permanece no CaptureService.
        // Não executar toques automaticamente nesta etapa de autorização.
    }

    override fun onInterrupt() = Unit
}
