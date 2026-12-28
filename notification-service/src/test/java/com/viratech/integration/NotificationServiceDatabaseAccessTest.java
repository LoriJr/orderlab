package com.viratech.integration;

import com.viratech.clients.NotificationClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Acesso do notification-service ao banco (requisito R9 da spec), pela conexao que o
 * proprio servico usa.
 *
 * <p>O {@code NotificationServiceGrantMigrationTest} do {@code orderlab-api} verifica a
 * migration V5; aqui se verifica o servico em execucao e que ele nao tem nenhuma
 * permissao alem das previstas, em todas as tabelas do esquema.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NotificationServiceDatabaseAccessTest extends NotificationServiceTestbase {

    @Autowired private JdbcTemplate jdbcTemplate;

    @MockitoBean private NotificationClient notificationClient;

    @Test
    @DisplayName("as unicas permissoes em tabelas sao SELECT e UPDATE em notification_tasks (R9)")
    void onlySelectAndUpdateOnNotificationTasks() {
        assertThat(jdbcTemplate.queryForList("""
                SELECT c.relname || ':' || p.privilege
                  FROM pg_class c
                 CROSS JOIN unnest(ARRAY['SELECT', 'INSERT', 'UPDATE', 'DELETE',
                                         'TRUNCATE', 'REFERENCES', 'TRIGGER']) AS p(privilege)
                 WHERE c.relnamespace = 'public'::regnamespace
                   AND c.relkind IN ('r', 'p', 'v', 'm')
                   AND has_table_privilege(c.oid, p.privilege)
                """, String.class))
                .containsExactlyInAnyOrder("notification_tasks:SELECT", "notification_tasks:UPDATE");
    }

    @Test
    @DisplayName("le e atualiza notification_tasks (R9)")
    void readsAndUpdatesNotificationTasks() {
        Long taskId = insertPendingTask(300L);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT order_id FROM notification_tasks WHERE id = ?", Long.class, taskId)).isEqualTo(300L);
        assertThat(jdbcTemplate.update(
                "UPDATE notification_tasks SET order_id = order_id WHERE id = ?", taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("nao le pedidos, nao insere, nao apaga e nao cria tabelas (R9)")
    void deniesEverythingElse() {
        assertDenied("SELECT * FROM orders", "table orders");
        assertDenied("SELECT * FROM order_items", "table order_items");
        assertDenied("""
                INSERT INTO notification_tasks
                    (order_id, consumer_email, content, status, attempts, created_at)
                VALUES (301, 'variantc@test.com', 'Order: 301', 'PENDING', 0, now())
                """, "table notification_tasks");
        assertDenied("DELETE FROM notification_tasks", "table notification_tasks");
        // So a API executa migrations.
        assertDenied("CREATE TABLE notification_service_table (id BIGINT)", "schema public");
    }

    private void assertDenied(String sql, String target) {
        assertThatThrownBy(() -> jdbcTemplate.execute(sql))
                .hasStackTraceContaining("permission denied for " + target);
    }
}
