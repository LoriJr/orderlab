package com.viratech.integration;

import com.viratech.clients.NotificationClient;
import com.viratech.dtos.NotificationRequest;
import com.viratech.enums.NotificationStatus;
import com.viratech.models.NotificationTask;
import com.viratech.repositories.NotificationTaskRepository;
import com.viratech.worker.NotificationWorker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * O notification-service sobe com {@code ddl-auto=validate} e o usuario restrito, conclui
 * uma tarefa gravada fora dele (requisito R2 da spec) e encerra de forma ordenada (R11).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NotificationServiceProcessingTest extends NotificationServiceTestbase {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    @Autowired private Environment environment;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private NotificationTaskRepository taskRepository;
    @Autowired private NotificationWorker worker;

    @MockitoBean private NotificationClient notificationClient;

    @Test
    @DisplayName("sobe com validate e usuario restrito e conclui a tarefa (R2)")
    void startsAndCompletesTask() {
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(jdbcTemplate.queryForObject("SELECT current_user", String.class))
                .isEqualTo(NotificationPostgresContainer.SERVICE_USER);

        Long taskId = insertPendingTask(1L);

        await().atMost(TIMEOUT).until(() -> statusOf(taskId) == NotificationStatus.COMPLETED);
        NotificationTask task = taskRepository.findById(taskId).orElseThrow();
        assertThat(task.getAttempts()).isEqualTo(1);
        assertThat(task.getStartedAt()).isNotNull();
        assertThat(task.getCompletedAt()).isNotNull();
        assertThat(task.getLastError()).isNull();
        verify(notificationClient, times(1))
                .send(taskId, new NotificationRequest("variantc@test.com", "Order: 1"));
    }

    @Test
    @DisplayName("ao parar, espera o envio em curso e nao busca novas tarefas (R11)")
    void stopWaitsForInFlightTask() throws Exception {
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(inv -> {
            sending.countDown();
            release.await(10, TimeUnit.SECONDS);
            return null;
        }).when(notificationClient).send(any(), any());

        try {
            Long inFlight = insertPendingTask(2L);
            assertThat(sending.await(10, TimeUnit.SECONDS)).isTrue();

            CompletableFuture<Void> stop = CompletableFuture.runAsync(worker::stop);
            await().atMost(TIMEOUT).until(() -> !worker.isRunning());
            assertThat(stop).isNotDone();

            release.countDown();
            stop.get(10, TimeUnit.SECONDS);
            assertThat(statusOf(inFlight)).isEqualTo(NotificationStatus.COMPLETED);

            Long afterStop = insertPendingTask(3L);
            await()
                    .during(Duration.ofMillis(500))
                    .atMost(TIMEOUT)
                    .until(() -> statusOf(afterStop) == NotificationStatus.PENDING);
        } finally {
            release.countDown();
            worker.start();
        }
    }

    private NotificationStatus statusOf(Long taskId) {
        return taskRepository.findById(taskId).orElseThrow().getStatus();
    }
}
