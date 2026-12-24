# Resultados do teste de carga: `GET /{codigo}` com e sem cache

Este relatório responde a um dos critérios de pronto do projeto: **qual é o p95 do redirecionamento com e sem o cache Redis**.

## Resumo

| Carga | Cenário | p50 | p95 | p99 | máximo | iterações perdidas |
|---|---|---|---|---|---|---|
| 500 req/s | sem cache | 1,00 ms | **1,56 ms** | 2,18 ms | 16,6 ms | 0 |
| 500 req/s | com cache | 0,86 ms | **1,18 ms** | 2,00 ms | 18,9 ms | 53 |
| 2.000 req/s | sem cache | 1,03 ms | **1,60 ms** | 5,25 ms | 221,2 ms | 574 |
| 2.000 req/s | com cache | 0,52 ms | **1,02 ms** | 1,12 ms | 10,2 ms | 34 |

Ganho do cache:

| Carga | p95 | p99 | máximo |
|---|---|---|---|
| 500 req/s | −24% (1,56 → 1,18 ms) | −8% (2,18 → 2,00 ms) | sem diferença relevante |
| 2.000 req/s | **−36%** (1,60 → 1,02 ms) | **−79%** (5,25 → 1,12 ms) | **−95%** (221 → 10 ms) |

**Conclusão:** com carga baixa o banco local responde tão rápido que o cache ajuda pouco. Quando a carga aperta, o cenário sem cache começa a ter **cauda**: o p99 sobe e aparecem picos de centenas de milissegundos. O cache elimina essa cauda. É por isso que o efeito aparece no **p99 e no máximo**, e quase nada na mediana.

## Como o teste foi feito

- **Ferramenta:** k6, com o script [`redirecionar.js`](redirecionar.js).
- **Massa:** o `setup()` cria 200 links pela própria API (`POST /shorten-url`), e cada requisição sorteia um deles.
- **Executor `constant-arrival-rate` (modelo aberto):** o k6 dispara N requisições por segundo, não importa quanto a API demore. Assim, uma API lenta não "freia" o gerador e a lentidão aparece no resultado, em vez de sumir (*coordinated omission*).
- **Aquecimento:** 15 s a 200 req/s, fora da medição. Os números acima vêm apenas da fase `medicao` (`http_req_duration{fase:medicao}`), de 60 s.
- **`redirects: 0`:** o k6 mede só a resposta 302 da API, sem seguir o link de destino.
- **Ambiente:** uma única máquina de desenvolvimento. A aplicação roda no Java 25, o PostgreSQL 18 e o Redis 8 rodam em Docker, e o k6 roda na mesma máquina.
- **Limite de requisições desligado** (`ENCURTADOR_LIMITE_ATIVO=false`). Ligado, o teste mediria o 429 da etapa 8.
- **Cache desligado** no cenário "sem cache" (`ENCURTADOR_CACHE_ATIVO=false`): todo `GET` vai ao banco.

### Conferência do ambiente

Antes de aceitar cada resultado, as métricas da aplicação foram conferidas em `/actuator/metrics/encurtador.cache`:

- **Com cache, 2.000 req/s:** 122.764 acertos (`resultado=acerto`) e 0 leituras com o cache desligado. Praticamente só a primeira leitura de cada um dos 200 links foi ao banco.
- **Sem cache:** 155.304 leituras com o cache desligado (`resultado=desligado`) e 0 acertos.

Essa conferência pegou um erro real. A primeira rodada de 2.000 req/s foi feita achando que o cache estava ligado, mas a aplicação no ar era a do cenário sem cache. O arquivo foi renomeado para `sem-cache-2000.json` e a rodada com cache foi refeita.

**Lição:** em teste de carga, confirme o ambiente por uma métrica antes de confiar no número.

## Interpretação

1. **Por que a diferença é pequena a 500 req/s?** A busca no banco é um `SELECT` pelo índice único de `codigo`, num PostgreSQL na mesma máquina. Isso leva bem menos de 1 ms, praticamente o mesmo custo de ida e volta ao Redis. O cache troca uma viagem rápida por outra um pouco mais rápida.
2. **Por que a diferença cresce a 2.000 req/s?** Sem cache, toda requisição precisa de uma conexão do pool do banco (HikariCP, 10 conexões por padrão). Com 2.000 req/s, as requisições começam a **esperar na fila do pool**, e a espera aparece como cauda: p99 de 5 ms e máximo de 221 ms. As 574 iterações perdidas apontam o mesmo: as respostas demoraram, o k6 precisou abrir mais usuários virtuais e não conseguiu disparar tudo na hora. Com cache, o banco quase não é usado e a cauda some.
3. **Por que "com cache a 2.000/s" ficou mais rápido que "com cache a 500/s"?** Com mais tráfego, a JIT da JVM otimiza o caminho quente mais cedo, e a CPU fica em frequência alta o tempo todo. Há também o ruído de uma única rodada por cenário. **Diferenças abaixo de ~0,3 ms aqui não são conclusivas.**
4. **Em produção a diferença seria maior.** O banco fica em outra máquina, a rede soma de 0,5 a 2 ms por consulta, a tabela tem milhões de linhas e o banco é disputado por outras consultas, como a gravação de links novos e o lote de contagem de cliques.

## Limitações

- Só uma rodada por cenário. O ideal seriam de 3 a 5, reportando a mediana dos p95.
- O k6 e a aplicação dividem a mesma CPU: o gerador de carga influencia o que mede.
- Todos os 200 links cabem no cache. No mundo real o tráfego é concentrado (poucos links recebem a maioria dos acessos), o que também favorece o cache, mas aparecem faltas por expiração do TTL.
- Os *thresholds* do script (p95 < 50 ms e mais de 99% de respostas 302) passaram em todos os cenários. Esses limites são uma meta de serviço, não uma comparação entre os cenários.

## Como reproduzir

```powershell
# Terminal 1: aplicação (Java 25 no JAVA_HOME), sem o limite de requisições
$env:ENCURTADOR_LIMITE_ATIVO = "false"
# Para o cenário sem cache, também:  $env:ENCURTADOR_CACHE_ATIVO = "false"
.\mvnw.cmd spring-boot:run

# Terminal 2: carga
k6 run -e CENARIO=com-cache carga/redirecionar.js
k6 run -e CENARIO=com-cache-2000 -e TAXA=2000 carga/redirecionar.js

# Conferir o cache
curl.exe "localhost:8080/actuator/metrics/encurtador.cache?tag=resultado:acerto"
```

Os resumos completos que o k6 gerou estão em [`resultados/`](resultados/).
