# Encurtador de URL

![CI](https://github.com/gabrielmartins7/projeto-2-encurtador-url/actions/workflows/ci.yml/badge.svg)

API que encurta URLs, redireciona pelo código curto e conta os acessos. Os links expiram, as leituras passam por um cache Redis e cada IP tem um limite de requisições. A API continua de pé quando o Redis cai.

Projeto de estudo, inspirado no desafio público de encurtador de URL do backend-br.

**Stack:** Java 25, Spring Boot 4, Maven, PostgreSQL 18, Flyway, Redis 8, Micrometer, Testcontainers, k6 e GitHub Actions.

## Endpoints

| Método | Caminho | Resposta |
|---|---|---|
| `POST` | `/shorten-url` | `200` com o link curto, `400` URL inválida, `429` limite atingido, `503` sem código livre |
| `GET` | `/{codigo}` | `302` para a URL original, `404` código inexistente ou link expirado, `429` limite atingido |

### POST /shorten-url

```json
{ "url": "https://exemplo.com/um/caminho/bem/comprido" }
```

Resposta:

```json
{ "url": "http://localhost:8080/aZ3kP9q", "expiraEm": "2027-01-22T13:00:00Z" }
```

- **Validação da URL:** precisa começar com `http://` ou `https://` e ter no máximo 2.048 caracteres.
- **O código:** são 7 caracteres sorteados com `SecureRandom` entre `0-9`, `A-Z` e `a-z`.
- **Colisão:** se o código sorteado já existir, a API sorteia outro, até 5 vezes. Se todas colidirem, responde `503`.

### GET /{codigo}

- **Resposta `302 Found`:** traz o header `Location` com a URL original e `Cache-Control: no-store`.
  - **302 e não 301:** o navegador guarda o 301 para sempre. Os acessos seguintes não chegariam à API, então não seriam contados, e o link continuaria abrindo depois de expirar.
- **Link expirado ou inexistente:** `404`, no formato [ProblemDetail](https://www.rfc-editor.org/rfc/rfc9457).

### Exemplos com curl

No PowerShell, use `curl.exe`, porque o `curl` sozinho é outro comando.

```bash
curl -X POST localhost:8080/shorten-url -H "Content-Type: application/json" \
     -d '{"url": "https://exemplo.com"}'
curl -i localhost:8080/aZ3kP9q
```

## Como rodar

Precisa do **JDK 25** no `JAVA_HOME` e do **Docker** ligado. Com outra versão do Java, o build para no início com uma mensagem do `maven-enforcer-plugin`.

```bash
./mvnw spring-boot:run        # Linux/macOS
.\mvnw.cmd spring-boot:run    # Windows
```

O [Docker Compose Support](https://docs.spring.io/spring-boot/reference/features/dev-services.html) do Spring Boot lê o [`compose.yaml`](compose.yaml), sobe o PostgreSQL e o Redis e aponta a aplicação para eles. Não precisa rodar `docker compose up` antes.

O Flyway cria a tabela na subida, pela [`V1__cria_tabela_link.sql`](src/main/resources/db/migration/V1__cria_tabela_link.sql).

| Endereço | O que é |
|---|---|
| http://localhost:8080/actuator/health | Saúde completa (banco e Redis) |
| http://localhost:8080/actuator/health/essencial | Saúde sem o Redis: continua `UP` quando o Redis cai |
| http://localhost:8080/actuator/metrics | Métricas (veja a lista abaixo) |

## Configuração

Os valores ficam no [`application.properties`](src/main/resources/application.properties) e podem ser trocados por variável de ambiente.

| Propriedade | Variável de ambiente | Padrão | O que faz |
|---|---|---|---|
| `encurtador.url-base` | `ENCURTADOR_URLBASE` | `http://localhost:8080` | Início do link curto devolvido |
| `encurtador.validade` | `ENCURTADOR_VALIDADE` | `30d` | Quanto tempo o link vale |
| `encurtador.tamanho-codigo` | `ENCURTADOR_TAMANHOCODIGO` | `7` | Caracteres do código (5 a 10) |
| `encurtador.cache.ativo` | `ENCURTADOR_CACHE_ATIVO` | `true` | Liga ou desliga o cache Redis |
| `encurtador.cache.ttl` | `ENCURTADOR_CACHE_TTL` | `1h` | Tempo máximo de um link no cache |
| `encurtador.limite.ativo` | `ENCURTADOR_LIMITE_ATIVO` | `true` | Liga ou desliga o limite por IP |
| `encurtador.limite.janela` | `ENCURTADOR_LIMITE_JANELA` | `1m` | Tamanho da janela do limite |
| `encurtador.limite.criar` | `ENCURTADOR_LIMITE_CRIAR` | `10` | `POST /shorten-url` por IP por janela |
| `encurtador.limite.abrir` | `ENCURTADOR_LIMITE_ABRIR` | `120` | `GET /{codigo}` por IP por janela |
| `encurtador.contagem.intervalo` | `ENCURTADOR_CONTAGEM_INTERVALO` | `5s` | De quanto em quanto tempo os cliques vão para o banco |

## Como funciona

### Cache (cache-aside)

1. O `GET /{codigo}` procura a chave `link:<codigo>` no Redis.
2. Se não achar, busca no PostgreSQL e guarda no Redis.
3. O TTL é o menor entre `encurtador.cache.ttl` e o tempo que falta para o link expirar. Assim o cache nunca guarda um link além da validade dele. Mesmo quando a leitura vem do cache, a expiração é conferida de novo.

### Redis fora do ar

- **Timeout curto:** o timeout do Redis é de 300 ms, contra 60 s no padrão do Lettuce.
- **Disjuntor (circuit breaker):** depois de uma falha, o cache e o limite deixam de chamar o Redis por 30 s e a API segue só com o banco. Sem o disjuntor, cada requisição esperaria o timeout.
- **Limite de requisições:** sem Redis, ele libera tudo (*fail-open*). Derrubar o serviço por falta do contador seria pior que ficar sem limite por alguns segundos.

### Limite de requisições por IP

- **Janela fixa no Redis:** a chave é `limite:<grupo>:<ip>:<início da janela>`, incrementada por um script Lua atômico (`INCR` + `PEXPIRE`).
- **Grupos separados:** criar links (`criar`) e abrir links (`abrir`) têm limites diferentes. Os `404` também contam, para atrapalhar quem tenta adivinhar códigos.
- **Headers:** toda resposta traz `RateLimit-Limit`, `RateLimit-Remaining` e `RateLimit-Reset`. O `429` também traz `Retry-After`.

### Contagem de acessos

- **Fora do caminho da resposta:** o redirecionamento não escreve no banco. Cada clique soma num mapa em memória.
- **Gravação em lote:** a cada 5 s, um `@Scheduled` grava tudo de uma vez, com um `UPDATE link SET acessos = acessos + ?` por link num `batchUpdate`.
- **Se o banco falhar:** os cliques voltam para a fila e vão no próximo lote.
- **No desligamento:** a aplicação grava o que falta antes de parar.
- **Custo:** a contagem é **eventualmente consistente**. O número no banco pode estar até 5 s atrasado.

## Métricas

| Métrica | Tipo | O que mede |
|---|---|---|
| `encurtador.cache` (tag `resultado`) | Counter | `acerto`, `falta`, `erro`, `pulado` (disjuntor aberto), `desligado` |
| `encurtador.limite` (tags `grupo`, `resultado`) | Counter | `permitido`, `bloqueado`, `sem-redis` |
| `encurtador.contagem` (tag `resultado`) | Counter | Cliques `gravado` ou `descartado` (link apagado) |
| `encurtador.contagem.pendentes` | Gauge | Cliques em memória esperando o próximo lote |

Exemplo: http://localhost:8080/actuator/metrics/encurtador.cache?tag=resultado:acerto

## Testes

```bash
./mvnw verify
```

São 72 testes. Os de integração sobem PostgreSQL e Redis de verdade com **Testcontainers**, então o Docker precisa estar ligado.

- **API:** validação, `302`, `404` (código inexistente, expirado, formato inválido), limites de expiração ao segundo e 50 acessos concorrentes.
- **Banco:** restrições da tabela, código único e a soma atômica de acessos.
- **Cache:** acerto e falta, TTL limitado pela validade, link apagado que sai do cache e cache desligado.
- **Redis fora do ar:** a API encurta e redireciona, o disjuntor abre e fecha, o health se separa e o limite libera.
- **Limite:** `429` com `Retry-After`, um limite por IP, grupos separados e janela que vira.
- **Contagem:** lote, falha do banco que devolve os cliques, link apagado e 20 threads somando 10.000 cliques sem perder nenhum.

## Teste de carga

O script [`carga/redirecionar.js`](carga/redirecionar.js) usa o **k6** a taxa constante, com aquecimento separado da medição. O relatório completo está em [`carga/RESULTADOS.md`](carga/RESULTADOS.md).

| 2.000 req/s | sem cache | com cache |
|---|---|---|
| p95 | 1,60 ms | **1,02 ms** |
| p99 | 5,25 ms | **1,12 ms** |
| máximo | 221 ms | **10 ms** |

```bash
ENCURTADOR_LIMITE_ATIVO=false ./mvnw spring-boot:run
k6 run -e CENARIO=com-cache -e TAXA=2000 carga/redirecionar.js
```

## Esteira

O GitHub Actions ([`ci.yml`](.github/workflows/ci.yml)) roda em todo pull request e em todo push na `main`:

1. **`testes`:** `./mvnw verify` com Testcontainers.
2. **`carga`:** sobe a aplicação com PostgreSQL e Redis e roda o k6 em carga leve, como teste de fumaça. O job falha se o p95 passar de 50 ms ou se as respostas `302` ficarem abaixo de 99%.

A `main` é protegida: só aceita merge por pull request com os dois jobs verdes.

## Decisões técnicas

- **PostgreSQL com restrições na tabela:** código único, formato do código (`CHECK`) e `expira_em > criado_em`. O banco recusa dado errado mesmo que o código Java tenha bug.
- **Colisão tratada pelo índice único:** em vez de "consultar e depois inserir", a inserção é a fonte da verdade. Se duas requisições sortearem o mesmo código ao mesmo tempo, o índice barra uma delas e ela sorteia de novo.
- **Sem cache negativo:** códigos inexistentes não vão para o Redis. Quem tenta adivinhar códigos já esbarra no limite por IP.
- **`getRemoteAddr()` para identificar o IP:** o `X-Forwarded-For` pode ser falsificado pelo cliente. Atrás de um proxy confiável, o certo é ligar `server.forward-headers-strategy=native`.
- **Relógio injetado (`Clock`):** os testes de expiração e de janela do limite avançam o tempo sem `Thread.sleep`.
