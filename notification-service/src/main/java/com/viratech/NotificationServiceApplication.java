package com.viratech;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Variante C: processo que executa o worker de notificacoes fora da API.
 *
 * <p>Nao tem regra propria: worker, reserva, envio e novas tentativas sao as classes do
 * {@code orderlab-core}, as mesmas da Variante B. O worker e ligado por
 * {@code orderlab.role=notification-service}, definido no {@code application.yaml}.
 *
 * <p>Fica no pacote {@code com.viratech} para que o Spring encontre as classes do
 * {@code orderlab-core}, como ja ocorre na API.
 */
@SpringBootApplication
public class NotificationServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(NotificationServiceApplication.class, args);
	}

}
