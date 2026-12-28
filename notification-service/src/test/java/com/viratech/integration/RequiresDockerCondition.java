package com.viratech.integration;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.DockerClientFactory;

/**
 * Pula (sem falhar) os testes que exigem o contenedor PostgreSQL quando nao ha Docker.
 * Mesma condicao usada nos testes do {@code orderlab-api}.
 */
public class RequiresDockerCondition implements ExecutionCondition {

    private static volatile Boolean dockerAvailable;

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (dockerAvailable == null) {
            dockerAvailable = DockerClientFactory.instance().isDockerAvailable();
        }

        return dockerAvailable
                ? ConditionEvaluationResult.enabled("Ambiente Docker disponivel")
                : ConditionEvaluationResult.disabled(
                        "Docker indisponivel - pulando testes que exigem o contenedor PostgreSQL");
    }
}
