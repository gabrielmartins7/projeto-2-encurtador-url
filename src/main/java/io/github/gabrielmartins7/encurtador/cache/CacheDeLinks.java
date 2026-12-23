package io.github.gabrielmartins7.encurtador.cache;

import io.github.gabrielmartins7.encurtador.config.EncurtadorProperties;
import io.github.gabrielmartins7.encurtador.resiliencia.Disjuntor;
import io.github.gabrielmartins7.encurtador.service.LinkResolvido;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Cache dos links no Redis, no padrão <b>cache-aside</b> ("cache ao lado"): a aplicação olha primeiro o cache; se não
 * achar, busca no banco e guarda no cache para a próxima vez. O banco continua sendo a fonte da verdade.
 *
 * <pre>
 *   1º GET /aZ3k9Qx  → Redis: não tem (falta) → PostgreSQL: SELECT → guarda no Redis → 302
 *   2º GET /aZ3k9Qx  → Redis: tem (acerto)    → 302, sem SELECT no banco
 * </pre>
 *
 * <p><b>Como fica no Redis</b> (dá para ver com {@code docker compose exec redis redis-cli}):
 * <pre>
 *   127.0.0.1:6379&gt; GET link:aZ3k9Qx
 *   "42|2027-01-22T12:00:00Z|https://backendbrasil.com.br"
 *   127.0.0.1:6379&gt; TTL link:aZ3k9Qx
 *   (integer) 3587          ← segundos até o Redis apagar a chave sozinho
 * </pre>
 * <ul>
 *   <li><b>Chave {@code link:<codigo>}:</b> o prefixo separa "assuntos" no mesmo Redis (na etapa 8 vamos ter as
 *       chaves do limite de requisições). É a convenção da comunidade Redis: {@code tipo:id}.</li>
 *   <li><b>Valor {@code id|expiraEm|url}:</b> um texto só, com a URL por último. Assim a URL pode até ter "|" no meio:
 *       o {@code split("\\|", 3)} corta só nos 2 primeiros. Poderia ser JSON; texto simples é menor e não depende de
 *       biblioteca.</li>
 *   <li><b>Por que um comando só ({@code SET chave valor EX segundos})?</b> Com um HASH seriam dois comandos (HSET e
 *       EXPIRE). Se a aplicação caísse entre os dois, a chave ficaria no Redis para sempre, sem TTL.</li>
 * </ul>
 *
 * <p><b>Por que aqui é fácil cachear?</b> Link não muda depois de criado (não tem edição). O problema clássico de
 * cache, "o dado mudou no banco e o cache ficou velho", praticamente não existe. A única exceção é o link sumir do
 * banco; o {@code LinkService} trata isso chamando {@link #remover(String)}.
 *
 * <p><b>O Redis é opcional.</b> Se ele cair, toda chamada aqui engole o erro, registra no log e devolve "não achei".
 * A API continua funcionando, só que lendo tudo do banco (mais lenta, mas no ar). Para não pagar o timeout em toda
 * requisição, depois de uma falha o cache fica <b>pausado</b> por {@code encurtador.cache.pausa-apos-falha}, com o
 * {@link Disjuntor} (circuit breaker) explicado na classe dele.
 *
 * <p><b>Métricas</b> (Micrometer), em {@code GET /actuator/metrics/encurtador.cache?tag=resultado:acerto}:
 * {@code acerto} (achou no Redis), {@code falta} (não achou, foi ao banco), {@code erro} (Redis falhou),
 * {@code pulado} (cache pausado pelo disjuntor) e {@code desligado} (encurtador.cache.ativo=false).
 * A taxa de acerto = acerto / (acerto + falta) diz se o cache está valendo a pena.
 */
@Component
public class CacheDeLinks {

    /** Prefixo das chaves. "aZ3k9Qx" vira "link:aZ3k9Qx". */
    static final String PREFIXO = "link:";

    /**
     * {@code StringRedisTemplate}: o cliente Redis do Spring que trabalha com chave e valor em texto. O Spring Boot
     * cria este bean sozinho porque o starter data-redis está no pom. Por baixo ele usa o Lettuce.
     */
    private final StringRedisTemplate redis;
    private final EncurtadorProperties.Cache configuracao;
    private final Clock relogio;

    private final Counter acertos;
    private final Counter faltas;
    private final Counter erros;
    private final Counter pulados;
    private final Counter desligados;

    /** Desarma por {@code pausa-apos-falha} quando o Redis falha. Só deste componente (o limitador tem o dele). */
    private final Disjuntor disjuntor;

    public CacheDeLinks(StringRedisTemplate redis, EncurtadorProperties propriedades, Clock relogio,
                        MeterRegistry metricas) {
        this.redis = redis;
        this.configuracao = propriedades.cache();
        this.relogio = relogio;
        // Um contador por resultado, todos com o mesmo nome e uma "tag" diferente. Assim um painel (Grafana)
        // consegue somar tudo ou separar por resultado.
        this.acertos = contador(metricas, "acerto");
        this.faltas = contador(metricas, "falta");
        this.erros = contador(metricas, "erro");
        this.pulados = contador(metricas, "pulado");
        this.desligados = contador(metricas, "desligado");
        this.disjuntor = new Disjuntor("cache", configuracao.pausaAposFalha(), relogio);
    }

    private static Counter contador(MeterRegistry metricas, String resultado) {
        return Counter.builder("encurtador.cache")
                .description("Leituras do cache de links, por resultado")
                .tag("resultado", resultado)
                .register(metricas);
    }

    /**
     * Procura o link no Redis: {@code GET link:aZ3k9Qx}.
     *
     * @return o link, se estava no cache; vazio se não estava, se o Redis falhou ou se o cache está pausado.
     *         Para quem chama, os três casos são iguais: "vá ao banco".
     */
    public Optional<LinkResolvido> buscar(String codigo) {
        if (!configuracao.ativo()) { // encurtador.cache.ativo=false: finge que nunca acha, todo GET vai ao banco
            desligados.increment();
            return Optional.empty();
        }
        if (disjuntor.aberto()) {
            pulados.increment();
            return Optional.empty();
        }
        try {
            String valor = redis.opsForValue().get(PREFIXO + codigo); // null = chave não existe (ou o TTL acabou)
            if (valor == null) {
                faltas.increment();
                return Optional.empty();
            }
            acertos.increment();
            return Optional.of(ler(codigo, valor));
        } catch (DataAccessException falha) {
            // DataAccessException: a exceção "mãe" de erros de dados no Spring. Cobre Redis fora do ar
            // (RedisConnectionFailureException), timeout (QueryTimeoutException) etc.
            registrarFalha("ler", codigo, falha);
            return Optional.empty();
        }
    }

    /**
     * Guarda o link no Redis: {@code SET link:aZ3k9Qx "42|2027-01-22T12:00:00Z|https://..." EX 3600}.
     *
     * <p><b>O TTL é o menor entre o configurado e o tempo que falta para o link vencer.</b> Com ttl = 1h:
     * <ul>
     *   <li>link vence daqui a 30 dias → fica 1h no cache;</li>
     *   <li>link vence daqui a 10 minutos → fica só 10 minutos, e o Redis apaga junto com o vencimento;</li>
     *   <li>link já venceu → nem entra no cache.</li>
     * </ul>
     */
    public void guardar(LinkResolvido link) {
        if (!configuracao.ativo() || disjuntor.aberto()) {
            return;
        }
        Duration ateVencer = Duration.between(Instant.now(relogio), link.expiraEm());
        Duration ttl = ateVencer.compareTo(configuracao.ttl()) < 0 ? ateVencer : configuracao.ttl();
        if (ttl.isZero() || ttl.isNegative()) {
            return;
        }
        try {
            // set(chave, valor, Duration) = SET ... PX milissegundos: grava valor e TTL num comando só (atômico).
            redis.opsForValue().set(PREFIXO + link.codigo(), escrever(link), ttl);
        } catch (DataAccessException falha) {
            registrarFalha("gravar", link.codigo(), falha);
        }
    }

    /** Tira o link do cache: {@code DEL link:aZ3k9Qx}. Usado quando o link sumiu do banco. */
    public void remover(String codigo) {
        if (!configuracao.ativo() || disjuntor.aberto()) {
            return;
        }
        try {
            redis.delete(PREFIXO + codigo);
        } catch (DataAccessException falha) {
            registrarFalha("remover", codigo, falha);
        }
    }

    /** "42|2027-01-22T12:00:00Z|https://backendbrasil.com.br" (o Instant.toString() já sai no formato ISO-8601). */
    private static String escrever(LinkResolvido link) {
        return link.id() + "|" + link.expiraEm() + "|" + link.urlOriginal();
    }

    /** O contrário do {@link #escrever}: corta em no máximo 3 partes, então "|" dentro da URL não atrapalha. */
    private static LinkResolvido ler(String codigo, String valor) {
        String[] partes = valor.split("\\|", 3); // "\\|" porque split usa regex e | sozinho é "ou" em regex
        return new LinkResolvido(Long.valueOf(partes[0]), codigo, partes[2], Instant.parse(partes[1]));
    }

    /** Conta o erro na métrica e desarma o disjuntor (o log fica por conta dele). */
    private void registrarFalha(String operacao, String codigo, DataAccessException falha) {
        erros.increment();
        disjuntor.registrarFalha(operacao + " o codigo " + codigo, falha);
    }
}
