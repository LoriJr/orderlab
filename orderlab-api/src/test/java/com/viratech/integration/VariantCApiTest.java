package com.viratech.integration;

import com.viratech.clients.NotificationClient;
import com.viratech.dispatch.ExternalNotificationDispatcher;
import com.viratech.dispatch.NotificationDispatcher;
import com.viratech.dtos.CreateOrderRequest;
import com.viratech.dtos.OrderItemRequest;
import com.viratech.enums.NotificationStatus;
import com.viratech.models.NotificationTask;
import com.viratech.repositories.NotificationTaskRepository;
import com.viratech.worker.NotificationWorker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API na Variante C, sem o notification-service no ar (requisitos R1 e R4 da spec):
 * o POST responde 201, a tarefa fica PENDING, o simulador nao recebe chamada e nao
 * ha worker no processo da API.
 *
 * <p>A busca do worker e encurtada para 20 ms: se ele fosse ligado por engano, a
 * tarefa sairia de PENDING dentro do periodo observado. A tarefa e apagada ao fim
 * para nao ser processada pelas suites da B, que compartilham o banco.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "orderlab.variant=C",
        "orderlab.worker.poll-interval-ms=20"
})
class VariantCApiTest extends PostgresTestbase {

    private static final Duration OBSERVATION = Duration.ofSeconds(1);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private NotificationTaskRepository taskRepository;
    @Autowired private NotificationDispatcher dispatcher;
    @Autowired private ObjectProvider<NotificationWorker> worker;

    @MockitoBean private NotificationClient notificationClient;

    @Test
    @DisplayName("variante C: dispatcher externo e nenhum worker na API (R4)")
    void variantC_contextHasNoWorker() {
        assertThat(dispatcher).isInstanceOf(ExternalNotificationDispatcher.class);
        assertThat(worker.getIfAvailable()).isNull();
    }

    @Test
    @DisplayName("variante C: POST responde 201 e a tarefa fica PENDING, sem envio (R1)")
    void variantC_taskStaysPending() throws Exception {
        var request = new CreateOrderRequest("Variant C Buyer", "variantc@test.com",
                List.of(new OrderItemRequest("Widget", 2, new BigDecimal("25.00"))));

        MvcResult created = mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn();
        long orderId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();
        Long taskId = taskRepository.findByOrderId(orderId).orElseThrow().getId();

        try {
            await()
                    .during(OBSERVATION)
                    .atMost(TIMEOUT)
                    .pollInterval(Duration.ofMillis(50))
                    .until(() -> taskRepository.findById(taskId).orElseThrow().getStatus() == NotificationStatus.PENDING);

            NotificationTask task = taskRepository.findById(taskId).orElseThrow();
            assertThat(task.getAttempts()).isZero();
            assertThat(task.getStartedAt()).isNull();
            assertThat(task.getCompletedAt()).isNull();
            assertThat(task.getLastError()).isNull();
            verify(notificationClient, never()).send(any(), any());
        } finally {
            taskRepository.deleteById(taskId);
        }
    }
}
