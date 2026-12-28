package com.viratech.integration;

import com.viratech.clients.NotificationClient;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.RestClient;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contexto do notification-service (requisito R10 da spec): sobe com
 * {@code ddl-auto=validate}, sem classes de pedido, e mostra no {@code /actuator/info}
 * a variante C e os mesmos valores da API.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NotificationServiceContextTest extends NotificationServiceTestbase {

    private static final Path API_CONFIG =
            Path.of("..", "orderlab-api", "src", "main", "resources", "application.yaml");

    /** Configuracoes que precisam ser iguais em B e C. A variante, por definicao, e diferente. */
    private static final List<String> SHARED_PREFIXES =
            List.of("orderlab.worker.", "orderlab.retry.", "orderlab.notification.");

    @Autowired private Environment environment;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @MockitoBean private NotificationClient notificationClient;

    @Test
    @DisplayName("sobe com validate e sem classes de pedido")
    void startsWithoutOrderClasses() {
        assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        assertThat(entityManagerFactory.getMetamodel().getEntities().stream()
                .map(entity -> entity.getJavaType().getName())
                .toList())
                .containsExactly("com.viratech.models.NotificationTask");
        assertThat(List.of(
                "com.viratech.models.Order",
                "com.viratech.models.OrderItem",
                "com.viratech.services.OrderService",
                "com.viratech.controllers.OrderController",
                "com.viratech.dispatch.NotificationDispatcher"))
                .noneMatch(name -> ClassUtils.isPresent(name, getClass().getClassLoader()));
    }

    @Test
    @DisplayName("/actuator/info mostra a variante C, a concorrencia, as tentativas e as iteracoes (R10)")
    void infoShowsConfigurationInUse() {
        Map<String, Object> info = RestClient.create()
                .get()
                .uri("http://localhost:" + environment.getProperty("local.server.port") + "/actuator/info")
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {
                });

        assertThat(info).isNotNull();
        assertThat(info.get("orderlab")).isEqualTo(Map.of(
                "variant", "C",
                "worker-concurrency", "16",
                "retry-max-attempts", "5",
                "cpu-work-iterations", "0"));
    }

    @Test
    @DisplayName("worker, novas tentativas e preparacao tem os mesmos valores do application.yaml da API (R10)")
    void sameValuesAsApi() {
        Map<String, String> service = sharedValues(new ClassPathResource("application.yaml"));
        Map<String, String> api = sharedValues(new FileSystemResource(API_CONFIG));

        assertThat(service).isNotEmpty().isEqualTo(api);
    }

    private static Map<String, String> sharedValues(Resource yaml) {
        YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
        factory.setResources(yaml);
        Properties properties = factory.getObject();

        Map<String, String> values = new TreeMap<>();
        properties.forEach((key, value) -> {
            if (SHARED_PREFIXES.stream().anyMatch(key.toString()::startsWith)) {
                values.put(key.toString(), value.toString());
            }
        });
        return values;
    }
}
