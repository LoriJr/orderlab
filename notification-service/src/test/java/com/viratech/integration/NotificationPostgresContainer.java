package com.viratech.integration;

import org.flywaydb.core.Flyway;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;

/**
 * Contenedor PostgreSQL dos testes do notification-service, preparado como na Variante C:
 * o usuario restrito nasce no script de inicializacao do Compose e as tabelas vem das
 * migrations do {@code orderlab-api}, aplicadas pelo dono do banco.
 *
 * Padrao singleton: iniciado uma unica vez por JVM, como no {@code orderlab-api}.
 */
public final class NotificationPostgresContainer {

    static final String SERVICE_USER = "notification_service";
    static final String SERVICE_PASSWORD = "notification_test";

    private static final String INIT_SCRIPT = "02-create-notification-user.sh";
    private static final Path MIGRATIONS =
            Path.of("..", "orderlab-api", "src", "main", "resources", "db", "migration");

    private static final PostgreSQLContainer<?> CONTAINER =
            new PostgreSQLContainer<>("postgres:18")
                    .withDatabaseName("orderlab_test")
                    .withUsername("test")
                    .withPassword("test")
                    .withEnv("NOTIFICATION_DB_PASSWORD", SERVICE_PASSWORD)
                    .withCopyFileToContainer(
                            MountableFile.forHostPath(Path.of("..", "docker", "postgres", "init", INIT_SCRIPT)),
                            "/docker-entrypoint-initdb.d/" + INIT_SCRIPT);

    static {
        CONTAINER.start();
        Flyway.configure()
                .dataSource(CONTAINER.getJdbcUrl(), CONTAINER.getUsername(), CONTAINER.getPassword())
                .locations("filesystem:" + MIGRATIONS.toAbsolutePath().normalize())
                .load()
                .migrate();
    }

    private NotificationPostgresContainer() {
    }

    public static PostgreSQLContainer<?> get() {
        return CONTAINER;
    }
}
