package com.viratech.dispatch;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Variante C: a notificacao e processada fora da API, pelo notification-service.
 *
 * <p>Quando {@code dispatch} e chamado, a tarefa ja esta persistida como PENDING e a
 * transacao do pedido ja foi confirmada (contrato de {@link NotificationDispatcher}).
 * Essa linha no banco e a propria entrega: nao ha chamada direta entre API e servico.
 *
 * <p>Em relacao a {@link BackgroundNotificationDispatcher} (Variante B), muda apenas
 * onde o worker executa. Na API com variante C nenhum worker e ligado.
 */
@Slf4j
@Service
@ConditionalOnProperty(prefix = "orderlab", name = "variant", havingValue = "C")
public class ExternalNotificationDispatcher implements NotificationDispatcher {

    @Override
    public void dispatch(Long taskId) {
        log.debug("Notification task {} left PENDING for the notification-service", taskId);
    }
}
