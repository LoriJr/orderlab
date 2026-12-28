package com.viratech.integration;

import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Base dos testes do notification-service. Usa o {@code application.yaml} de producao e
 * troca so a conexao, que continua sendo feita com o usuario restrito.
 *
 * <p>As tarefas sao inseridas pelo dono do banco, no papel da API: o usuario do servico
 * nao pode inserir (requisito R9 da spec).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(RequiresDockerCondition.class)
abstract class NotificationServiceTestbase {

    @DynamicPropertySource
    static void postgresProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> NotificationPostgresContainer.get().getJdbcUrl());
        registry.add("spring.datasource.username", () -> NotificationPostgresContainer.SERVICE_USER);
        registry.add("spring.datasource.password", () -> NotificationPostgresContainer.SERVICE_PASSWORD);
    }

    static Long insertPendingTask(long orderId) {
        PostgreSQLContainer<?> container = NotificationPostgresContainer.get();
        JdbcTemplate owner = new JdbcTemplate(new DriverManagerDataSource(
                container.getJdbcUrl(), container.getUsername(), container.getPassword()));

        return owner.queryForObject("""
                INSERT INTO notification_tasks
                    (order_id, consumer_email, content, status, attempts, created_at)
                VALUES (?, 'variantc@test.com', ?, 'PENDING', 0, now())
                RETURNING id
                """, Long.class, orderId, "Order: " + orderId);
    }
}
