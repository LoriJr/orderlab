package com.viratech.integration;

import com.viratech.worker.NotificationTaskClaimer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Migration V5 com e sem o usuario {@code notification_service} (requisito R9 da spec).
 *
 * <p>Usuarios do PostgreSQL valem para o servidor inteiro. Por isso o caso com o usuario
 * tem um contenedor proprio, criado com o mesmo script de inicializacao do Compose, e o
 * contenedor compartilhado continua sem o usuario, como nas Variantes A e B.
 */
@ExtendWith(RequiresDockerCondition.class)
@DisplayName("Migration V5: permissoes do notification-service")
class NotificationServiceGrantMigrationTest {

    private static final String INIT_SCRIPT = "02-create-notification-user.sh";
    private static final String SERVICE_USER = "notification_service";
    private static final String SERVICE_PASSWORD = "notification_test";

    @Test
    @DisplayName("sem o usuario (A e B): V5 aplica e nao cria o usuario")
    void v5AppliesWithoutUser() {
        PostgreSQLContainer<?> shared = OrderlabPostgresContainer.get();
        jdbc(shared.getJdbcUrl(), shared.getUsername(), shared.getPassword())
                .execute("CREATE DATABASE v5_sem_usuario");
        String url = shared.getJdbcUrl()
                .replace("/" + shared.getDatabaseName(), "/v5_sem_usuario");

        migrate(url, shared.getUsername(), shared.getPassword());

        JdbcTemplate owner = jdbc(url, shared.getUsername(), shared.getPassword());
        assertThat(v5Applied(owner)).isTrue();
        assertThat(owner.queryForObject(
                "SELECT count(*) FROM pg_roles WHERE rolname = ?", Integer.class, SERVICE_USER)).isZero();
    }

    @Test
    @DisplayName("com o usuario (C): reserva tarefas, mas nao le pedidos, nao insere e nao apaga (R9)")
    void v5GrantsOnlyNotificationTasks() {
        try (PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:18")
                .withDatabaseName("orderlab_test")
                .withUsername("test")
                .withPassword("test")
                .withEnv("NOTIFICATION_DB_PASSWORD", SERVICE_PASSWORD)
                .withCopyFileToContainer(
                        MountableFile.forHostPath(Path.of("..", "docker", "postgres", "init", INIT_SCRIPT)),
                        "/docker-entrypoint-initdb.d/" + INIT_SCRIPT)) {
            container.start();
            String url = container.getJdbcUrl();

            migrate(url, container.getUsername(), container.getPassword());

            JdbcTemplate owner = jdbc(url, container.getUsername(), container.getPassword());
            assertThat(v5Applied(owner)).isTrue();
            Long taskId = owner.queryForObject("""
                    INSERT INTO notification_tasks
                        (order_id, consumer_email, content, status, attempts, created_at)
                    VALUES (1, 'v5@test.com', 'Order: 1', 'PENDING', 0, now())
                    RETURNING id
                    """, Long.class);

            JdbcTemplate service = jdbc(url, SERVICE_USER, SERVICE_PASSWORD);
            assertThat(new NotificationTaskClaimer(service).claim(1, Duration.ofSeconds(60)))
                    .containsExactly(taskId);
            assertThat(service.queryForObject(
                    "SELECT status FROM notification_tasks WHERE id = ?", String.class, taskId))
                    .isEqualTo("PROCESSING");

            assertDenied(service, "SELECT * FROM orders", "orders");
            assertDenied(service, "SELECT * FROM order_items", "order_items");
            assertDenied(service, """
                    INSERT INTO notification_tasks
                        (order_id, consumer_email, content, status, attempts, created_at)
                    VALUES (2, 'v5@test.com', 'Order: 2', 'PENDING', 0, now())
                    """, "notification_tasks");
            assertDenied(service, "DELETE FROM notification_tasks", "notification_tasks");
        }
    }

    private static void migrate(String url, String username, String password) {
        Flyway.configure().dataSource(url, username, password).load().migrate();
    }

    private static boolean v5Applied(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '5'", Boolean.class));
    }

    private static JdbcTemplate jdbc(String url, String username, String password) {
        return new JdbcTemplate(new DriverManagerDataSource(url, username, password));
    }

    private static void assertDenied(JdbcTemplate jdbc, String sql, String table) {
        assertThatThrownBy(() -> jdbc.execute(sql))
                .hasStackTraceContaining("permission denied for table " + table);
    }
}
