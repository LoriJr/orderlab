# Estratégia de variantes (padrão Strategy) e a base de testes

Documento de apoio à documentação dos **testes das variantes A, B e C**. Explica *por que* o
padrão **Strategy** foi adotado, como ele é aplicado no OrderLab e, sobretudo, **como essa
escolha sustenta a estratégia de testes** do experimento do TCC («Evolução de monólito para
microsserviços»).

> Visão resumida equivalente no [`README.md`](../README.md), seção
> *Estratégia de variantes (padrão Strategy)*. O contrato em código está documentado no
> Javadoc de `com.viratech.dispatch.NotificationDispatcher`.

---

## 1. Contexto: o que realmente varia entre A, B e C

O experimento compara três organizações de processamento da notificação de pedido:

| Variante | Organização | Situação |
| --- | --- | --- |
| **A** | Monólito com tentativa **síncrona** no caminho da requisição | Implementada |
| **B** | Processamento **assíncrono no mesmo processo** | Implementada |
| **C** | Processamento em **serviço separado** (worker) | Implementada |

O ponto-chave: **o "o quê" não muda** — a notificação sempre sai, a tarefa sempre termina em
`COMPLETED`/`FAILED` e o efeito é equivalente. **O que muda é o "como" e o "quando"** do
processamento. Essa é exatamente a condição em que o padrão Strategy se aplica.

## 2. O problema antes do Strategy

Originalmente o `OrderService` dependia **diretamente** do serviço concreto de notificação e o
chamava de forma síncrona e incondicional:

```java
// ANTES: ponto de variação soldado no fluxo de criação
private final NotificationService notificationService;
...
notificationService.process(result.notificationTaskId());
```

Consequências: o "como processar" estava **fixo em tempo de compilação**, não havia como trocar
A/B/C sem editar o `OrderService`, e o teste não tinha como variar a estratégia sem variar o
fluxo.

## 3. A decisão: Strategy como ponto de troca

A decisão foi isolada atrás de uma abstração única:

```java
// OrderService: não conhece a variante; apenas entrega a tarefa para processamento
private final NotificationDispatcher notificationDispatcher;
...
notificationDispatcher.dispatch(result.notificationTaskId());
```

```java
// Contrato comum a todas as variantes
public interface NotificationDispatcher {
    void dispatch(Long taskId);
}
```

A implementação concreta é escolhida **em inicialização**, pela propriedade
`orderlab.variant` (configurada em `application.yaml`; no Docker Compose, pela variável
`ORDERLAB_VARIANT`), por meio de `@ConditionalOnProperty`:

```java
@Service
@ConditionalOnProperty(prefix = "orderlab", name = "variant",
                       havingValue = "A", matchIfMissing = true)
public class SynchronousNotificationDispatcher implements NotificationDispatcher {
    @Override public void dispatch(Long taskId) {
        notificationService.process(taskId);   // Variante A = delega (mesma lógica de antes)
    }
}
```

```java
@Service
@ConditionalOnProperty(prefix = "orderlab", name = "variant", havingValue = "B")
public class BackgroundNotificationDispatcher implements NotificationDispatcher {
    @Override public void dispatch(Long taskId) {
        // Variante B = nada a processar aqui; a tarefa PENDING no banco é a fila do worker
        log.debug("Notification task {} left PENDING for the background worker", taskId);
    }
}
```

| Variante | Implementação do dispatcher | Seleção |
| --- | --- | --- |
| A | `SynchronousNotificationDispatcher` | `havingValue = "A"`, `matchIfMissing = true` |
| B | `BackgroundNotificationDispatcher`, com o `NotificationWorker` no mesmo processo | `havingValue = "B"` |
| C | `ExternalNotificationDispatcher`, com o `NotificationWorker` no `notification-service` | `havingValue = "C"` |

O `NotificationWorker` tem condição própria: liga com `orderlab.variant=B` ou com
`orderlab.role=notification-service`, propriedade que só existe no `application.yaml` do serviço.
Assim, na C, a API nunca liga um segundo worker.

**Benefício central:** trocar de variante é **mudança de configuração**, não de código. É o
princípio **Aberto-Fechado (Open/Closed — OCP)** do SOLID: o módulo de criação de pedidos
permanece fechado para modificação e aberto para extensão por novas variantes.

### Variante A — estado atual

A Variante A é **conservadora de comportamento**: `dispatch(taskId)` apenas delega para
`NotificationService.process(taskId)`. A introdução do Strategy foi um *refactoring* que
preserva 100% do comportamento anterior — **sem** assincronia, retry ou persistência.

### Variante B — estado atual

Na Variante B, `dispatch(taskId)` **não processa nada**: a resposta HTTP sai logo depois de
gravar o pedido e a tarefa. A linha `PENDING` no banco é o único canal até o processamento, que
ocorre em segundo plano, no mesmo processo da API:

| Componente | Papel |
| --- | --- |
| `NotificationWorker` | Busca tarefas a cada `orderlab.worker.poll-interval-ms` (100 ms) e limita os envios simultâneos a `orderlab.worker.concurrency` (16) |
| `NotificationTaskClaimer` | Reserva tarefas com `FOR UPDATE SKIP LOCKED`: as `PENDING` já liberadas e as `PROCESSING` com reserva vencida (60 s) |
| `NotificationService.processClaimed` | Prepara e envia a tarefa reservada; o método `process`, da Variante A, não mudou |
| `NotificationRetryPolicy` | Define quantas tentativas fazer e a espera entre elas (`orderlab.retry.*`) |
| `NotificationPreparer` | Trabalho de CPU sintético e configurável, desligado por padrão (0 iterações) |

O `OrderService` não foi alterado para receber a B, o que confirma na prática o princípio
Aberto-Fechado descrito acima. A migration V4 acrescentou `next_attempt_at` e um índice parcial
para a busca do worker.

### Variante C — estado atual

Na Variante C, `dispatch(taskId)` também **não processa nada**. A diferença em relação à B é **onde**
o worker executa: o mesmo `NotificationWorker` roda em outro processo, o `notification-service`. Não há
chamada direta entre a API e o serviço; a linha `PENDING` no banco continua sendo o único canal.

O `OrderService` também não foi alterado para receber a C. O banco é compartilhado, e o serviço usa um
usuário restrito, com permissões concedidas pela migration V5. Módulos, recursos, execução e requisitos
estão em [`variante-c.md`](variante-c.md).

## 4. Contrato exigido de qualquer variante (para manter equivalência)

Para que os testes de equivalência funcionem "iguais" entre A/B/C, toda implementação de
`NotificationDispatcher` deve:

1. Assumir que a tarefa **já foi persistida como `PENDING`** e a transação de criação,
   **confirmada antes** do despacho.
2. Conduzir a tarefa a um **estado terminal** (`COMPLETED`/`FAILED`) reutilizando
   `NotificationService` / `NotificationTaskService`. Na A, isso ocorre dentro do próprio
   `dispatch`; na B e na C, quem conduz é o `NotificationWorker`, depois do retorno do `dispatch`.
3. **Não alterar o resultado final** — o único ponto de divergência permitido é o
   **momento** da conclusão.

## 5. Como o Strategy sustenta a base de testes

A equivalência funcional entre variantes é possível *porque* o Strategy mantém a
**assinatura do fluxo estável** (`OrderService.createOrder` → `dispatch`). Sobre isso, a
infraestrutura de teste é:

| Artefato | Papel | Depende da variante? |
| --- | --- | --- |
| `OrderlabPostgresContainer` | Contêiner **singleton** `postgres:18` compartilhado (mesmo motor do `docker-compose`), iniciado uma vez por JVM | **Não** — é só o banco |
| `PostgresTestbase` | Base que injeta via `@DynamicPropertySource`: datasource do contêiner, **Flyway habilitado**, `ddl-auto=validate`, dialeto PostgreSQL | **Não** — cada classe de teste define a sua; sem definição, vale **A** |
| `PostgresMigrationsTest` | Prova que as migrations V1–V5 produzem schema **compatível com as entidades** (`validate`) e aceitam escrita/leitura sobre Postgres real | **Não** — variante-agnóstico |
| `VariantAFunctionalEquivalenceTest` | Percorre os cenários do simulador e afirma o **estado final** da tarefa | **Sim** — é sobre o dispatcher |
| `VariantBFunctionalEquivalenceTest` | Percorre os **mesmos cenários** com `orderlab.variant=B`, aguardando o estado final | **Sim** — é sobre o dispatcher e o worker |
| `NotificationWorkerIntegrationTest` | Verifica as garantias da B: resposta antes da notificação, nova tentativa, recuperação de tarefa interrompida e envio único | **Sim** — só B |
| `VariantCApiTest` | Verifica a API com `orderlab.variant=C`: a tarefa fica `PENDING` e não há worker no processo | **Sim** — só C |
| `VariantCFunctionalEquivalenceTest` | Percorre os **mesmos cenários** no `notification-service`, aguardando o estado final | **Sim** — é sobre o worker no serviço |

Os testes da C no `notification-service` usam uma base própria (`NotificationServiceTestbase`), que
conecta com o usuário restrito. A lista completa, por requisito, está em [`variante-c.md`](variante-c.md).

### 5.1 `PostgresMigrationsTest` — vale para A, B e C

Como schema e migrations **não dependem** do dispatcher, este teste **não muda** entre as
variantes. Isso se confirmou na B: a migration V4 entrou sem alterar o teste. Na C, a V5 também. Ele é a garantia de que o banco compartilhado (usado também na C)
continua compatível com as entidades em qualquer variante.

### 5.2 Testando cada variante (regra prática)

Como `@ConditionalOnProperty` é resolvido **na subida do contexto Spring**, a variante é
definida **por contexto**, não por invocação de um `@ParameterizedTest`. Para exercitar B/C:

- subir um **contexto com a variante desejada**. Os testes da B, por exemplo, usam
  `@TestPropertySource(properties = "orderlab.variant=B")`, com esperas curtas entre tentativas
  para não aguardar os tempos do protocolo. Como o contêiner é singleton, o
  **mesmo PostgreSQL é reaproveitado** entre contextos.
- o **estado final esperado é o mesmo**; o que muda é o **timing**:
    - **A** (síncrona): ao retornar de `createOrder`, o estado já está terminal no banco.
    - **B/C** (assíncronas): logo após `createOrder` a tarefa pode estar `PENDING`/`PROCESSING`;
      o teste deve **aguardar o estado terminal** (polling/Awaitility) antes de afirmar.
- os testes com worker ativo usam `@DirtiesContext(AFTER_CLASS)`: o contexto é encerrado ao fim da
  classe, para o worker **parar** e não processar tarefas de outras suítes no mesmo banco.

> Estratégia adotada: em vez de extrair uma base comum (`FunctionalEquivalenceTestBase`), a B
> ganhou uma classe própria no mesmo formato da A. Assim o teste da A ficou **intocado** e as duas
> percorrem o mesmo eixo de cenários (`SUCCESS`, `HTTP_FAILURE`, `UNREACHABLE`). A C seguiu
> o mesmo caminho, com a sua classe no `notification-service`.

### 5.3 Execução

```bash
# Todos os testes, nos três módulos
./mvnw verify

# Só os testes de integração citados acima (Postgres real via Testcontainers)
./mvnw -Dtest=PostgresMigrationsTest,VariantAFunctionalEquivalenceTest,VariantBFunctionalEquivalenceTest,NotificationWorkerIntegrationTest,VariantCApiTest,VariantCFunctionalEquivalenceTest \
  -Dsurefire.failIfNoSpecifiedTests=false verify
```

`-Dsurefire.failIfNoSpecifiedTests=false` é necessário porque nem todo módulo tem as classes
listadas; sem ele, o Maven para no primeiro módulo sem nenhuma delas.

Os testes de integração exigem o Docker ativo no **mesmo ambiente** em que o Maven roda; sem Docker, eles
são **pulados**, e não reprovados. O projeto usa a configuração padrão do Testcontainers, sem perfil Maven
nem variável própria: o **Ryuk**, contêiner auxiliar do Testcontainers, remove os contêineres de teste ao
fim da execução. Os 116 testes passaram assim no WSL2 em 28/12/2026, sem nenhum pulado.

## 6. Limitações a registrar (transparência para o estudo)

- **Variante C é mudança de topologia, não só de Strategy.** Na ponta da API, o Strategy cobre
  o despacho (a tarefa `PENDING` no banco, sem broker), mas a extração em microsserviço traz deployable
  separado, confiabilidade distribuída e observabilidade trans-processo — que a
  interface **não resolve sozinha**. Para B/C, os recursos de CPU/memória e a concorrência
  devem ser mantidos **equivalentes** na comparação.
- **A equivalência vale para condições estáveis do simulador.** Se a falha for temporária, a A
  termina em `FAILED` na única tentativa, enquanto B e C tentam de novo e podem terminar em
  `COMPLETED`. Essa diferença vem das novas tentativas e deve ser relatada como tal.
- **Envio único não é garantido só por B e C.** Uma tarefa recuperada pode ser enviada outra vez; quem
  descarta a repetição é o simulador, pela chave de idempotência (id da tarefa) mantida em memória.
- **O contrato `dispatch(Long taskId)` pressupõe reidratação pelo `id`** (banco compartilhado /
  outbox). Uma Variante C com **banco próprio** exigiria enriquecer a mensagem com o *payload*.
- **Equivalência ≠ desempenho.** O Strategy garante que os **estados finais** são comparáveis
  (pré-requisito para medir); a medição de latência/vazão é feita pelo piloto de carga
  (k6), não por estes testes.

## 7. Referências cruzadas

- [`README.md`](../README.md) — *Estratégia de variantes*, *Fluxo implementado*, *Prometheus e Grafana*.
- Javadoc de `com.viratech.dispatch.NotificationDispatcher` — contrato e topologia por variante.
- `orderlab-api/src/test/java/com/viratech/integration/` — `OrderlabPostgresContainer`, `PostgresTestbase`,
  `PostgresMigrationsTest`, `VariantAFunctionalEquivalenceTest`,
  `VariantBFunctionalEquivalenceTest`, `NotificationWorkerIntegrationTest`, `VariantCApiTest`.
- `notification-service/src/test/java/com/viratech/integration/` — `NotificationServiceTestbase`,
  `VariantCFunctionalEquivalenceTest` e os demais testes da C.
- `orderlab-core/src/main/java/com/viratech/worker/` — `NotificationWorker` e `NotificationTaskClaimer` (Variantes B e C).
- [`variante-c.md`](variante-c.md) — recursos, execução, comportamento em falhas e requisitos da C.
- Piloto de carga (k6) A/B/C — protocolo de coleta de desempenho do estudo.