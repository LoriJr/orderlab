# Variante C — processamento em serviço separado

Documento de apoio à Variante C do OrderLab. Explica o que muda em relação à Variante B, como
subir, conferir e encerrar o ambiente, e o que já foi testado.

> Visão resumida no [`README.md`](../README.md). A escolha do dispatcher por configuração está em
> [`estrategia-variantes-strategy.md`](estrategia-variantes-strategy.md).

---

## 1. Situação

| Item | Situação |
| --- | --- |
| Código, testes, imagem do serviço e Compose | Implementados |
| Teste com os contêineres reais, sem carga (R1 a R11) | Aprovado em 28/12/2026 |
| Imagens `0.3.0` da API e do serviço | Publicadas, construídas do commit `103f571` (tag `variante-c-0.3.0`) |
| Piloto de carga | Pendente |

Este documento descreve a construção. Ainda não há resultado de desempenho da C.

## 2. O que muda em relação à B

A C move o worker da B, sem mudar suas regras, para um processo próprio: o
`notification-service`. Pedidos e consultas continuam na API.

```mermaid
flowchart LR
    cliente[Cliente] -->|HTTP| api[API orderlab :9090]
    api -->|grava pedido e tarefa PENDING| db[(PostgreSQL)]
    servico[notification-service :9093] -->|reserva e atualiza tarefas| db
    servico -->|HTTP| simulador[Simulador :9091]
```

Não há chamada direta entre API e serviço. A tabela `notification_tasks` é a única ligação entre
os dois, como já era entre a API e o worker na B.

| | B | C |
| --- | --- | --- |
| Onde o worker executa | Processo da API | `notification-service` |
| Dispatcher da API | `BackgroundNotificationDispatcher` | `ExternalNotificationDispatcher` |
| Processos da aplicação | 1 | 2 |
| Imagens próprias (sem o simulador) | 1 | 2 |
| Arquivos do Compose | 1 | 2 |
| Usuários de banco da aplicação | 1 | 2 |

### O que fica igual

Para que a comparação B × C isole a extração, estes itens têm o mesmo valor nas duas:

| Item | Valor em B e C |
| --- | --- |
| Envios simultâneos | 16 no total, com uma réplica do serviço |
| Busca de tarefas | A cada 100 ms, com `FOR UPDATE SKIP LOCKED` |
| Tentativas | 6, com esperas de 5, 10, 20, 40 e 60 s (`ORDERLAB_RETRY_MAX_ATTEMPTS=6` no `.env`; sem a variável, são 5) |
| Prazo de reserva | 60 s |
| Tempos limite do cliente HTTP | Conexão 2 s, leitura 5 s |
| Chave de idempotência | Id da tarefa |
| Preparação com CPU | Mesmo `NotificationPreparer` e mesmo número de iterações |
| CPU, memória e conexões | Mesmo total, somando os processos (seção 5) |
| Contrato HTTP da API | Mesmos endpoints, respostas e códigos |

## 3. Código

| Módulo | Conteúdo | Gera |
| --- | --- | --- |
| `orderlab-core` | Tarefa, repositório, cliente do simulador, worker, reserva, novas tentativas e preparação | Biblioteca usada pelos outros dois |
| `orderlab-api` | Pedidos, controllers, dispatchers e migrações | Imagem `orderlab-app`, a mesma para A, B e C |
| `notification-service` | Classe principal, configuração e testes próprios | Imagem `notification-service` |

O que foi criado ou alterado para a C:

- **`ExternalNotificationDispatcher`** (`orderlab-api`): ativo com `orderlab.variant=C`. Não executa
  nada, porque a tarefa `PENDING` já gravada é a própria entrega.
- **Condição do `NotificationWorker`** (`orderlab-core`): o worker liga com `orderlab.variant=B` ou
  com `orderlab.role=notification-service`. Essa segunda propriedade só existe no
  `application.yaml` do serviço; por isso, na C, a API nunca liga um segundo worker.
- **`NotificationServiceApplication`** (`notification-service`): só inicia o processo. Não tem
  regra própria.

## 4. Banco de dados

API e serviço usam o mesmo PostgreSQL, com usuários diferentes:

| Quem | Pode | Não pode |
| --- | --- | --- |
| API (`POSTGRES_USER`) | Gravar a tarefa `PENDING` na transação do pedido, ler o estado e executar as migrações | É dona do banco: o que a impede de processar tarefas na C é não ter worker, e não uma permissão |
| Serviço (`notification_service`) | `SELECT` e `UPDATE` em `notification_tasks` | Ler pedidos e itens, inserir ou apagar tarefas, criar tabelas |

A preparação tem duas partes:

1. `docker/postgres/init/02-create-notification-user.sh` cria o usuário, com a senha
   `NOTIFICATION_DB_PASSWORD`. O PostgreSQL só executa esse script **com o volume vazio**.
2. A migração `V5` concede as permissões. Se o usuário não existir (A e B), ela não faz nada.

> **A C precisa começar com o volume do banco vazio.** Em um volume criado para A ou B, o usuário não
> existe. Criá-lo depois da `V5` também não resolve, porque o Flyway a aplica uma única vez.

O serviço não executa migrações: só confere o esquema ao subir (`ddl-auto: validate`).

## 5. Recursos

Os limites da API e do serviço, somados, são iguais ao limite da API na B:

| Recurso | B (API) | C: API | C: serviço | C: total |
| --- | --- | --- | --- | --- |
| CPU | 1,0 | 0,5 | 0,5 | 1,0 |
| Memória do contêiner | 1024 MiB | 576 MiB | 448 MiB | 1024 MiB |
| Heap máximo | 512 MiB | 320 MiB | 192 MiB | 512 MiB |
| Conexões com o banco | 10 | 5 | 5 | 10 |

A divisão é um ponto de partida. Se o piloto mostrar falta de memória em um dos lados, muda-se a
divisão, e não o total. Depois do piloto, ela fica congelada.

A primeira divisão era de 640 + 384 MiB. Em 30/12/2026 passou a 576 + 448 MiB, porque o serviço chegou
a 326,5 MiB (85% do limite) na fumaça a 10 req/s, enquanto a API usou 322,8 MiB (50%). O heap de cada
processo não mudou: sobram 256 MiB fora do heap em cada um. As rodadas anteriores a essa data usaram
a primeira divisão.

## 6. Como executar

Os comandos usam os dois arquivos do Compose. O `docker-compose.yaml` não mudou; o
`docker-compose.variante-c.yaml` acrescenta o que é da C.

### 6.1 Preparar o `.env`

Além das variáveis já usadas por A e B, defina:

```dotenv
ORDERLAB_RETRY_MAX_ATTEMPTS=6
NOTIFICATION_DB_PASSWORD=defina_mais_uma_senha_local
```

`ORDERLAB_VARIANT` não tem efeito aqui: o arquivo da C fixa a variante `C`.

### 6.2 Subir

As imagens `0.3.0` estão publicadas e são baixadas no primeiro uso. Se houver um ambiente anterior,
apague-o com os volumes. **O `-v` apaga os dados do banco, do Prometheus e do Grafana**; guarde antes
o que for necessário.

```bash
docker compose -f docker-compose.yaml -f docker-compose.variante-c.yaml down -v
docker compose -f docker-compose.yaml -f docker-compose.variante-c.yaml up -d --wait
```

O serviço só inicia depois que a API fica saudável, porque é ela que cria e migra as tabelas.

### 6.3 Conferir

```bash
docker compose -f docker-compose.yaml -f docker-compose.variante-c.yaml ps
curl -s localhost:9090/actuator/info
curl -s localhost:9093/actuator/info
```

Os dois `info` devem mostrar `variant` igual a `C` e os mesmos valores de `worker-concurrency` (16),
`retry-max-attempts` (6) e `cpu-work-iterations`.

O worker deve estar ativo só no serviço. O primeiro comando mostra o valor `16.0`; o segundo não
mostra nada:

```bash
curl -s localhost:9093/actuator/prometheus | grep '^orderlab_worker_concurrency'
curl -s localhost:9090/actuator/prometheus | grep '^orderlab_worker_concurrency'
```

Crie um pedido como no README e consulte `GET /api/v1/orders/{id}/notification`: em condições normais,
a tarefa chega a `COMPLETED`.

Para confirmar que o serviço não lê pedidos, o comando abaixo deve responder
`permission denied for table orders`:

```bash
docker compose -f docker-compose.yaml -f docker-compose.variante-c.yaml exec orderlab-db \
  sh -c 'PGPASSWORD="$NOTIFICATION_DB_PASSWORD" psql -h 127.0.0.1 -U notification_service -d "$POSTGRES_DB" -c "SELECT count(*) FROM orders"'
```

### 6.4 Encerrar

```bash
docker compose -f docker-compose.yaml -f docker-compose.variante-c.yaml down
```

O serviço para de buscar tarefas e espera os envios em curso por até 10 s. O Compose só força o
encerramento depois de 15 s.

### 6.5 Voltar para A ou B

Encerre a C com os dois arquivos **antes** de subir A ou B. Subir só o `docker-compose.yaml` deixa o
`notification-service` no ar, como contêiner órfão. Na B, isso significa dois workers e até 32 envios
simultâneos; na A, o serviço pode pegar a tarefa que a API ia processar. Nos dois casos, a medição é
inválida.

```bash
docker compose -f docker-compose.yaml -f docker-compose.variante-c.yaml down
ORDERLAB_VARIANT=B docker compose up -d --no-build
docker ps -a --filter name=notification-service
```

O último comando não deve listar nenhum contêiner. Se a C já foi encerrada só pela metade,
`docker compose down --remove-orphans` remove o que sobrou. Para medições, acrescente `-v` ao
primeiro comando e comece com volumes vazios.

## 7. Comportamento em falhas

| Situação | O que acontece |
| --- | --- |
| Serviço fora do ar | A API continua respondendo e gravando tarefas `PENDING`; elas são processadas na volta |
| API fora do ar | O serviço continua processando as tarefas já gravadas |
| Serviço interrompido durante um envio | A tarefa fica `PROCESSING` e volta a ser reservada depois de 60 s |
| Simulador fora do ar ou com erro HTTP | Nova tentativa agendada, como na B; `FAILED` depois da última |
| Banco fora do ar | Os dois processos são afetados |

Uma tarefa recuperada pode ser enviada de novo. Como na B, quem descarta a repetição é o simulador,
pela chave de idempotência mantida em memória.

## 8. Observabilidade

O Prometheus da C usa `monitoring/prometheus-variante-c.yml`, que acrescenta o job
`notification-service`. As métricas do worker (`orderlab_worker_*`) têm os mesmos nomes da B, mas vêm
do serviço, com `application="notification-service"`.

```promql
up{job="notification-service"}
orderlab_worker_inflight{application="notification-service"}
```

Ao comparar com a B, some CPU e memória da API e do serviço, e mantenha também os valores separados.

## 9. Requisitos e evidências

Os testes automatizados somam 116: 103 no `orderlab-api` e 13 no `notification-service`. O teste com
contêineres reais foi feito em 28/12/2026, sem carga.

| ID | Requisito | Teste automatizado | Contêineres reais |
| --- | --- | --- | --- |
| R1 | A API na C só grava pedido e tarefa | `VariantCApiTest` | Conferido |
| R2 | O serviço processa as tarefas gravadas pela API | `NotificationServiceProcessingTest`, `VariantCFunctionalEquivalenceTest` | Conferido |
| R3 | O resultado final é igual ao da B | `VariantCFunctionalEquivalenceTest` | Conferido |
| R4 | Só um processo tem worker ativo | `VariantCApiTest`, `NotificationWorkerActivationTest` | Conferido |
| R5 | Nenhuma tarefa é perdida ou entregue em dobro | — | Conferido só nas rodadas do teste; falta sob carga |
| R6 | A queda do serviço não derruba a API | — | Conferido; falta sob carga |
| R7 | A queda da API não para o serviço | — | Conferido; falta sob carga |
| R8 | Tarefas interrompidas são recuperadas | `NotificationServiceRecoveryTest` | Conferido; falta sob carga |
| R9 | O serviço acessa só dados de notificação | `NotificationServiceDatabaseAccessTest`, `NotificationServiceGrantMigrationTest` | Conferido |
| R10 | A configuração em uso é verificável | `NotificationServiceContextTest` | Conferido |
| R11 | O serviço encerra de forma ordenada | `NotificationServiceProcessingTest` | Conferido |
| R12 | A e B continuam iguais | Os 92 testes anteriores à C continuam passando | Faltam as rodadas de A e B na `0.3.0` |

Para executar os testes (os de integração precisam do Docker ativo):

```bash
./mvnw verify
./mvnw -pl notification-service -am verify   # orderlab-core e notification-service
```

## 10. Limitações a registrar

- **O banco é compartilhado.** Falha ou lentidão do PostgreSQL atinge os dois processos. A extração
  isola a falha do processo de notificação, não a do banco. Banco próprio fica como trabalho futuro.
- **O esquema da tabela é um contrato.** Mudar uma coluna de `notification_tasks` afeta a API e o serviço.
- **Limite de 0,5 CPU por processo.** Pode haver pausas por limite de CPU mesmo com uso médio baixo.
  Elas devem ser medidas no piloto e relatadas como custo da divisão.
- **Uma única réplica.** Duas réplicas do serviço dobrariam os envios simultâneos e invalidariam a
  comparação com a B.
- **Equivalência não é desempenho.** Os testes mostram que o resultado final é o mesmo; latência e
  vazão dependem do piloto de carga.
