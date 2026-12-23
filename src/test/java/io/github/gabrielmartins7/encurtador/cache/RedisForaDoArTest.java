package io.github.gabrielmartins7.encurtador.cache;

import com.jayway.jsonpath.JsonPath;
import io.github.gabrielmartins7.encurtador.RelogioAjustavel;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * O critério de pronto da etapa: <b>"Redis fora do ar não derruba a API"</b>.
 *
 * <p>Como simular o Redis fora? Esta classe NÃO usa o {@code TestcontainersConfiguration} (que sobe Postgres e
 * Redis). Ela tem a própria configuração, só com o Postgres, e aponta o Redis para a porta 1 do localhost, onde não
 * tem nada escutando. Toda tentativa de falar com o Redis dá "conexão recusada", igual a um Redis que caiu.
 *
 * <p>Por ter configuração diferente, o Spring sobe um contexto separado só para esta classe (os outros testes
 * continuam usando o deles, com Redis funcionando).
 */
@SpringBootTest(properties = {
        "spring.data.redis.host=localhost",
        "spring.data.redis.port=1", // porta sem ninguém escutando
        "encurtador.limite.criar=2" // limite baixo de propósito, para provar que sem Redis ele não bloqueia
})
@AutoConfigureMockMvc
@Import(RedisForaDoArTest.SoPostgres.class)
class RedisForaDoArTest {

    /** Configuração de teste só com o PostgreSQL. O {@code @ServiceConnection} liga o Spring no contêiner. */
    @TestConfiguration(proxyBeanMethods = false)
    static class SoPostgres {
        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer(DockerImageName.parse("postgres:18"));
        }
    }

    /**
     * Relógio que anda quando mandamos, para testar a pausa de 30 s sem esperar 30 s.
     * {@code static final}: o mesmo objeto é o bean do Spring e é o que o teste manipula.
     */
    private static final RelogioAjustavel RELOGIO = new RelogioAjustavel(Instant.parse("2026-12-23T12:00:00Z"));

    @TestBean
    Clock relogio;

    static Clock relogio() {
        return RELOGIO;
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    MeterRegistry metricas;

    /**
     * Anda 1 hora antes de cada teste: qualquer pausa deixada por um teste anterior (30 s) já acabou, e cada teste
     * começa com o cache "tentando o Redis".
     */
    @BeforeEach
    void encerrarPausaAnterior() {
        RELOGIO.avancar(Duration.ofHours(1));
    }

    /** Com o Redis fora: encurta (200), redireciona (302) duas vezes e o contador soma no banco normalmente. */
    @Test
    void encurtaERedirecionaSemRedis() throws Exception {
        String caminho = encurtar("https://backendbrasil.com.br");

        mvc.perform(get(caminho)).andExpect(status().isFound());
        mvc.perform(get(caminho)).andExpect(status().isFound());
    }

    /**
     * O disjuntor: a 1ª leitura tenta o Redis e falha (erro +1). Durante os 30 s seguintes ninguém tenta (pulado +2).
     * Passados os 30 s, a próxima leitura tenta de novo (erro +1 de novo, porque o Redis continua fora).
     */
    @Test
    void depoisDaFalhaPulaORedisDuranteAPausa() throws Exception {
        String caminho = encurtar("https://exemplo.com");
        double errosAntes = contador("erro");
        double puladosAntes = contador("pulado");

        mvc.perform(get(caminho)).andExpect(status().isFound()); // tenta o Redis, falha, pausa por 30 s
        mvc.perform(get(caminho)).andExpect(status().isFound()); // pausado: vai direto ao banco
        mvc.perform(get(caminho)).andExpect(status().isFound()); // pausado: vai direto ao banco

        assertThat(contador("erro") - errosAntes).isEqualTo(1);
        assertThat(contador("pulado") - puladosAntes).isEqualTo(2);

        RELOGIO.avancar(Duration.ofSeconds(31)); // a pausa acabou

        mvc.perform(get(caminho)).andExpect(status().isFound()); // tenta o Redis de novo, falha de novo
        assertThat(contador("erro") - errosAntes).isEqualTo(2);
    }

    /**
     * O health check: o geral fica DOWN (503) e mostra o Redis caído, mas o grupo "essencial" (ping + banco) fica UP
     * (200). É para o "essencial" que um orquestrador olharia antes de mandar tráfego para a aplicação.
     */
    @Test
    void healthEssencialContinuaUpSemRedis() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.components.redis.status").value("DOWN"));

        mvc.perform(get("/actuator/health/essencial"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.db.status").value("UP"));
    }

    /**
     * Limite sem Redis = libera tudo ("fail open", explicado no LimitadorDeRequisicoes). O limite de criação aqui é 2,
     * mas 5 POSTs seguidos passam, porque não há onde contar. A métrica "sem-redis" registra cada liberação às cegas.
     */
    @Test
    void limiteLiberaTudoSemRedis() throws Exception {
        double semRedisAntes = metricas.counter("encurtador.limite", "grupo", "criar", "resultado", "sem-redis").count();

        for (int i = 0; i < 5; i++) {
            encurtar("https://exemplo.com/" + i); // encurtar() já confere o 200
        }

        double semRedis = metricas.counter("encurtador.limite", "grupo", "criar", "resultado", "sem-redis").count();
        assertThat(semRedis - semRedisAntes).isEqualTo(5);
    }

    /** POST /shorten-url e devolve só o caminho da URL curta, ex.: "/aZ3k9Qx". */
    private String encurtar(String url) throws Exception {
        String resposta = mvc.perform(post("/shorten-url")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\": \"" + url + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return URI.create(JsonPath.read(resposta, "$.url")).getPath();
    }

    private double contador(String resultado) {
        return metricas.get("encurtador.cache").tag("resultado", resultado).counter().count();
    }
}
