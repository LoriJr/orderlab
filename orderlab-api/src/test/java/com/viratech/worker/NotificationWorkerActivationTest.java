package com.viratech.worker;

import com.viratech.dispatch.BackgroundNotificationDispatcher;
import com.viratech.dispatch.ExternalNotificationDispatcher;
import com.viratech.dispatch.NotificationDispatcher;
import com.viratech.dispatch.SynchronousNotificationDispatcher;
import com.viratech.services.NotificationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Ativacao do worker e do dispatcher por configuracao (requisito R4 da spec): os dois
 * devem concordar sobre a variante, em maiuscula ou minuscula. Se so o dispatcher da B
 * fosse ligado, as tarefas ficariam PENDING sem nenhum erro.
 *
 * <p>Nao usa banco nem Docker: as dependencias sao simuladas.
 */
class NotificationWorkerActivationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(NotificationTaskClaimer.class, () -> mock(NotificationTaskClaimer.class))
            .withBean(NotificationService.class, () -> mock(NotificationService.class));

    private final ApplicationContextRunner api = runner.withUserConfiguration(
            SynchronousNotificationDispatcher.class,
            BackgroundNotificationDispatcher.class,
            ExternalNotificationDispatcher.class,
            NotificationWorker.class);

    @ParameterizedTest(name = "API com variante {0}: worker ligado = {1}")
    @CsvSource({"A,false", "a,false", "B,true", "b,true", "C,false", "c,false"})
    void api_workerOnlyInVariantB(String variant, boolean workerExpected) {
        Class<? extends NotificationDispatcher> dispatcherExpected = switch (variant.toUpperCase()) {
            case "A" -> SynchronousNotificationDispatcher.class;
            case "B" -> BackgroundNotificationDispatcher.class;
            default -> ExternalNotificationDispatcher.class;
        };

        api.withPropertyValues("orderlab.variant=" + variant).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(NotificationDispatcher.class)).isInstanceOf(dispatcherExpected);
            assertThat(context.getBeansOfType(NotificationWorker.class)).hasSize(workerExpected ? 1 : 0);
        });
    }

    @Test
    @DisplayName("processo com orderlab.role=notification-service liga o worker na variante C")
    void notificationService_runsWorkerInVariantC() {
        runner.withUserConfiguration(NotificationWorker.class)
                .withPropertyValues("orderlab.variant=C", "orderlab.role=notification-service")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(NotificationWorker.class).isRunning()).isTrue();
                });
    }
}
