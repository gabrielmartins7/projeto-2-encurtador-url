package io.github.gabrielmartins7.encurtador.cache;

import io.github.gabrielmartins7.encurtador.RedisDeTeste;
import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.model.Link;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Com {@code encurtador.cache.ativo=false} (o cenário "sem cache" do teste de carga da etapa 10) a API funciona
 * igual, mas nada passa pelo Redis: toda leitura vai ao banco e nenhuma chave {@code link:*} é criada.
 * Cada leitura conta na métrica {@code encurtador.cache} com resultado "desligado".
 */
@SpringBootTest(properties = "encurtador.cache.ativo=false")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CacheDesligadoTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    LinkRepository repositorio;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MeterRegistry metricas;

    @Test
    void cacheDesligadoVaiSempreAoBancoENaoGravaNoRedis() throws Exception {
        repositorio.deleteAll();
        RedisDeTeste.limpar(redis);
        Instant agora = Instant.now();
        repositorio.saveAndFlush(new Link("SemCac1", "https://exemplo.com", agora, agora.plus(Duration.ofDays(1))));
        double antes = metricas.get("encurtador.cache").tag("resultado", "desligado").counter().count();

        mvc.perform(get("/SemCac1")).andExpect(status().isFound());
        mvc.perform(get("/SemCac1")).andExpect(status().isFound());

        assertThat(redis.hasKey("link:SemCac1")).isFalse();
        assertThat(metricas.get("encurtador.cache").tag("resultado", "desligado").counter().count() - antes)
                .isEqualTo(2);
    }
}
