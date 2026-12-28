package com.viratech.integration;

import com.viratech.clients.NotificationClient;
import com.viratech.dtos.NotificationRequest;
import com.viratech.enums.NotificationStatus;
import com.viratech.models.NotificationTask;
import com.viratech.repositories.NotificationTaskRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Equivalencia funcional da Variante C (requisitos R2 e R3 da spec): os mesmos cenarios
 * do simulador usados no {@code VariantBFunctionalEquivalenceTest} do {@code orderlab-api}
 * (sucesso, HTTP 5xx e indisponibilidade) devem terminar no mesmo estado, com o mesmo
 * {@code last_error} e o mesmo numero de tentativas.
 *
 * <p>Diferenca em relacao a B: a tarefa nao vem do OrderService. Ela e gravada pelo dono
 * do banco, no papel da API, porque o usuario do servico nao pode inserir.
 *
 * <p>Novas tentativas com os mesmos valores encurtados do teste da B (2 tentativas, 50 ms).
 */
@TestPropertySource(properties = {
        "orderlab.retry.max-attempts=2",
        "orderlab.retry.initial-backoff-ms=50",
        "orderlab.retry.max-backoff-ms=50",
        "orderlab.worker.poll-interval-ms=20"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VariantCFunctionalEquivalenceTest extends NotificationServiceTestbase {

    private static final Duration TERMINAL_TIMEOUT = Duration.ofSeconds(10);

    @Autowired private NotificationTaskRepository taskRepository;

    @MockitoBean private NotificationClient notificationClient;

    /** Condicao que o simulador impoe ao envio da notificacao. */
    enum SimOutcome {
        SUCCESS,
        HTTP_FAILURE,
        UNREACHABLE
    }

    static Stream<Arguments> scenarios() {
        return Stream.of(
                Arguments.of(SimOutcome.SUCCESS, NotificationStatus.COMPLETED, null, 1),
                Arguments.of(SimOutcome.HTTP_FAILURE, NotificationStatus.FAILED, "SIMULATOR_HTTP_503", 2),
                Arguments.of(SimOutcome.UNREACHABLE, NotificationStatus.FAILED, "SIMULATOR_COMMUNICATION_ERROR", 2)
        );
    }

    @ParameterizedTest(name = "variante C: simulador {0} -> tarefa termina em {1} com {3} tentativa(s)")
    @MethodSource("scenarios")
    void variantC_endStateMatchesVariantB(SimOutcome outcome,
                                          NotificationStatus expectedStatus,
                                          String expectedLastError,
                                          int expectedAttempts) {
        stubSimulator(outcome);

        long orderId = 100L + outcome.ordinal();
        Long taskId = insertPendingTask(orderId);

        // Variante C: o processamento ocorre no notification-service; espera o estado final.
        NotificationTask task = await()
                .atMost(TERMINAL_TIMEOUT)
                .pollInterval(Duration.ofMillis(50))
                .until(() -> taskRepository.findById(taskId).orElseThrow(),
                        t -> t.getStatus() == NotificationStatus.COMPLETED || t.getStatus() == NotificationStatus.FAILED);

        assertThat(task.getStatus()).isEqualTo(expectedStatus);
        assertThat(task.getLastError()).isEqualTo(expectedLastError);
        assertThat(task.getAttempts()).isEqualTo(expectedAttempts);
        assertThat(task.getNextAttemptAt()).isNull();
        if (expectedStatus == NotificationStatus.COMPLETED) {
            assertThat(task.getCompletedAt()).isNotNull();
        } else {
            assertThat(task.getCompletedAt()).isNull();
        }
        verify(notificationClient, times(expectedAttempts))
                .send(taskId, new NotificationRequest("variantc@test.com", "Order: " + orderId));
    }

    private void stubSimulator(SimOutcome outcome) {
        switch (outcome) {
            case SUCCESS -> doNothing().when(notificationClient).send(any(), any());
            case HTTP_FAILURE -> doThrow(new RestClientResponseException(
                    "simulated 503", HttpStatus.SERVICE_UNAVAILABLE, null,
                    new HttpHeaders(), null, null))
                    .when(notificationClient).send(any(), any());
            case UNREACHABLE -> doThrow(new ResourceAccessException("simulator unreachable"))
                    .when(notificationClient).send(any(), any());
        }
    }
}
