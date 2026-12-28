package com.viratech.integration;

import com.viratech.clients.NotificationClient;
import com.viratech.enums.NotificationStatus;
import com.viratech.models.NotificationTask;
import com.viratech.repositories.NotificationTaskRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Recuperacao de tarefas interrompidas (requisito R8 da spec): uma tarefa deixada em
 * PROCESSING por um servico que caiu e retomada quando a reserva vence, e nao antes.
 *
 * <p>Usa o prazo de 60 s do {@code application.yaml} de producao. Para nao esperar esse
 * tempo, a tarefa ja e gravada com {@code started_at} no passado.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NotificationServiceRecoveryTest extends NotificationServiceTestbase {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    @Autowired private NotificationTaskRepository taskRepository;

    @MockitoBean private NotificationClient notificationClient;

    @Test
    @DisplayName("tarefa PROCESSING com reserva vencida e retomada e concluida (R8)")
    void recoversTaskAfterLeaseExpires() {
        Long taskId = insertInterruptedTask(200L, 61);

        NotificationTask task = awaitCompleted(taskId);

        assertThat(task.getAttempts()).isEqualTo(2);
        assertThat(task.getCompletedAt()).isNotNull();
        assertThat(task.getLastError()).isNull();
        verify(notificationClient, times(1)).send(eq(taskId), any());
    }

    @Test
    @DisplayName("tarefa PROCESSING dentro do prazo de reserva nao e retomada (R8)")
    void keepsTaskWithinLease() {
        Long withinLease = insertInterruptedTask(201L, 30);
        Long expired = insertInterruptedTask(202L, 61);

        try {
            // A vencida, gravada depois, e concluida: o worker ja buscou tarefas com as duas no banco.
            awaitCompleted(expired);

            NotificationTask task = taskRepository.findById(withinLease).orElseThrow();
            assertThat(task.getStatus()).isEqualTo(NotificationStatus.PROCESSING);
            assertThat(task.getAttempts()).isEqualTo(1);
            verify(notificationClient, never()).send(eq(withinLease), any());
        } finally {
            owner().update("DELETE FROM notification_tasks WHERE id = ?", withinLease);
        }
    }

    private NotificationTask awaitCompleted(Long taskId) {
        return await()
                .atMost(TIMEOUT)
                .pollInterval(Duration.ofMillis(50))
                .until(() -> taskRepository.findById(taskId).orElseThrow(),
                        task -> task.getStatus() == NotificationStatus.COMPLETED);
    }

    /** Tarefa na primeira tentativa, reservada ha {@code startedSecondsAgo} segundos por um processo que caiu. */
    private static Long insertInterruptedTask(long orderId, int startedSecondsAgo) {
        return owner().queryForObject("""
                INSERT INTO notification_tasks
                    (order_id, consumer_email, content, status, attempts, created_at, started_at)
                VALUES (?, 'variantc@test.com', ?, 'PROCESSING', 1,
                        now() - make_interval(secs => ?), now() - make_interval(secs => ?))
                RETURNING id
                """, Long.class, orderId, "Order: " + orderId,
                (double) startedSecondsAgo, (double) startedSecondsAgo);
    }

    private static JdbcTemplate owner() {
        PostgreSQLContainer<?> container = NotificationPostgresContainer.get();
        return new JdbcTemplate(new DriverManagerDataSource(
                container.getJdbcUrl(), container.getUsername(), container.getPassword()));
    }
}
