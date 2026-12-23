package io.github.gabrielmartins7.encurtador.cache;

import io.github.gabrielmartins7.encurtador.RedisDeTeste;
import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.contagem.ContadorDeAcessos;
import io.github.gabrielmartins7.encurtador.model.Link;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Testes do cache-aside com um Redis 8 de verdade (Testcontainers), olhando por dentro do Redis: as chaves, os
 * valores e o TTL. É o que você faria à mão no {@code redis-cli}, só que automático.
 *
 * <p>As métricas (contadores {@code encurtador.cache}) são lidas como <b>diferença</b> (depois − antes), porque
 * os contadores somam desde que a aplicação subiu e outros testes também mexem neles.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CacheDeLinksTest {

    private static final Instant AGORA = Instant.parse("2026-12-23T12:00:00Z");
    private static final String DESTINO = "https://backendbrasil.com.br";

    @TestBean
    Clock relogio;

    static Clock relogio() {
        return Clock.fixed(AGORA, ZoneOffset.UTC);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    LinkRepository repositorio;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ContadorDeAcessos contadorDeAcessos;

    /** Onde o Micrometer guarda as métricas. O mesmo que o /actuator/metrics consulta. */
    @Autowired
    MeterRegistry metricas;

    @BeforeEach
    void limpar() {
        repositorio.deleteAll();
        RedisDeTeste.limpar(redis); // cache e contadores do limite
    }

    /**
     * O cache-aside na prática: o 1º GET é falta (vai ao banco e guarda), o 2º é acerto (vem do Redis).
     * Depois do 1º GET, a chave "link:Cache01" existe com o valor "id|expiraEm|url".
     */
    @Test
    void primeiroAcessoVaiAoBancoESegundoVemDoCache() throws Exception {
        Long id = gravar("Cache01", AGORA.plus(Duration.ofDays(30)));
        double faltasAntes = contador("falta");
        double acertosAntes = contador("acerto");

        mvc.perform(get("/Cache01")).andExpect(status().isFound());
        assertThat(contador("falta") - faltasAntes).isEqualTo(1);
        assertThat(redis.opsForValue().get("link:Cache01"))
                .isEqualTo(id + "|2027-01-22T12:00:00Z|" + DESTINO);

        mvc.perform(get("/Cache01"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", DESTINO));
        assertThat(contador("acerto") - acertosAntes).isEqualTo(1);
    }

    /** Link que vence em 30 dias fica no máximo o TTL configurado (1h = 3600 s) no Redis. */
    @Test
    void ttlNoMaximoOConfigurado() throws Exception {
        gravar("Longo01", AGORA.plus(Duration.ofDays(30)));

        mvc.perform(get("/Longo01")).andExpect(status().isFound());

        // getExpire devolve os segundos que faltam (o comando TTL do Redis). Uma folga de 5 s para a execução.
        assertThat(redis.getExpire("link:Longo01")).isBetween(3595L, 3600L);
    }

    /** Link que vence em 10 minutos fica só 10 minutos (600 s) no Redis: some junto com o vencimento. */
    @Test
    void ttlEncurtadoAteOVencimento() throws Exception {
        gravar("Curto01", AGORA.plus(Duration.ofMinutes(10)));

        mvc.perform(get("/Curto01")).andExpect(status().isFound());

        assertThat(redis.getExpire("link:Curto01")).isBetween(595L, 600L);
    }

    /** Link vencido responde 404 e não ocupa espaço no Redis. */
    @Test
    void linkVencidoNaoEntraNoCache() throws Exception {
        gravar("Venceu2", AGORA);

        mvc.perform(get("/Venceu2")).andExpect(status().isNotFound());

        assertThat(redis.hasKey("link:Venceu2")).isFalse();
    }

    /**
     * Mesmo que uma chave vencida esteja no Redis (ex.: relógios de máquinas diferentes, TTL mal calculado), o
     * service confere o vencimento e responde 404. O teste coloca a chave "na mão", com 1h de TTL.
     */
    @Test
    void vencimentoValeMesmoComOLinkNoCache() throws Exception {
        Long id = gravar("Velho02", AGORA.plus(Duration.ofDays(30)));
        redis.opsForValue().set("link:Velho02", id + "|2026-12-01T00:00:00Z|" + DESTINO, Duration.ofHours(1));

        mvc.perform(get("/Velho02"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("O link Velho02 expirou em 2026-12-01T00:00:00Z"));
    }

    /**
     * Link apagado do banco depois de entrar no cache. É a consistência eventual na prática:
     * <ol>
     *   <li>logo depois de apagar, o cache ainda redireciona (302): ninguém avisou o Redis;</li>
     *   <li>o lote de acessos roda, o UPDATE não acha a linha (0 alteradas) e o contador tira a chave do Redis;</li>
     *   <li>a partir daí, 404.</li>
     * </ol>
     * Sem o passo 2, o cache seguiria redirecionando até o TTL acabar (até 1h).
     */
    @Test
    void linkApagadoDoBancoSaiDoCacheNoProximoLote() throws Exception {
        gravar("Apaga01", AGORA.plus(Duration.ofDays(30)));
        mvc.perform(get("/Apaga01")).andExpect(status().isFound());
        contadorDeAcessos.descarregar();

        repositorio.deleteAll();

        mvc.perform(get("/Apaga01")).andExpect(status().isFound()); // 1. ainda no cache
        contadorDeAcessos.descarregar();                                      // 2. o lote percebe que o link sumiu
        assertThat(redis.hasKey("link:Apaga01")).isFalse();
        mvc.perform(get("/Apaga01")).andExpect(status().isNotFound()); // 3. agora 404
    }

    /** URL com "|" no meio volta inteira do cache (o split corta só nas 2 primeiras barras). */
    @Test
    void urlComBarraVerticalVoltaInteiraDoCache() throws Exception {
        String comBarra = "https://exemplo.com/busca?q=a|b|c";
        repositorio.saveAndFlush(new Link("Barra01", comBarra, AGORA, AGORA.plus(Duration.ofDays(30))));

        mvc.perform(get("/Barra01")).andExpect(status().isFound()); // falta: guarda no Redis
        mvc.perform(get("/Barra01"))                                // acerto: lê do Redis
                .andExpect(header().string("Location", comBarra));
    }

    /** Grava um link com o vencimento escolhido e devolve o id. */
    private Long gravar(String codigo, Instant expiraEm) {
        return repositorio.saveAndFlush(new Link(codigo, DESTINO, expiraEm.minus(Duration.ofDays(30)), expiraEm))
                .getId();
    }

    /** Valor atual do contador encurtador.cache com a tag resultado=... (ex.: "acerto"). */
    private double contador(String resultado) {
        return metricas.get("encurtador.cache").tag("resultado", resultado).counter().count();
    }
}
