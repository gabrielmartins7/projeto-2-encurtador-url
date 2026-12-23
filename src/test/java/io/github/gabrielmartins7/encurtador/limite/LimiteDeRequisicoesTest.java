package io.github.gabrielmartins7.encurtador.limite;

import io.github.gabrielmartins7.encurtador.RedisDeTeste;
import io.github.gabrielmartins7.encurtador.RelogioAjustavel;
import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Testes do limite de requisições por IP com um Redis 8 de verdade.
 *
 * <p>Limites pequenos, só para este teste (o {@code properties} do {@code @SpringBootTest} vence o
 * application.properties): 3 criações e 5 aberturas por minuto. Assim chegamos no 429 com poucas requisições.
 *
 * <p>O IP de cada requisição é escolhido pelo teste com {@link #doIp(String)}: o MockMvc deixa trocar o
 * {@code remoteAddr}, que é exatamente o que o interceptor lê. Os IPs 203.0.113.x são reservados para documentação
 * (RFC 5737): nunca pertencem a ninguém de verdade.
 */
@SpringBootTest(properties = {
        "encurtador.limite.criar=3",
        "encurtador.limite.abrir=5"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class LimiteDeRequisicoesTest {

    /** Início de uma janela "redonda": 12:00:00, então o Retry-After no começo é exatamente 60. */
    private static final Instant MEIO_DIA = Instant.parse("2026-12-23T12:00:00Z");

    private static final RelogioAjustavel RELOGIO = new RelogioAjustavel(MEIO_DIA);

    @TestBean
    Clock relogio;

    static Clock relogio() {
        return RELOGIO;
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    LinkRepository repositorio;

    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void limpar() {
        RELOGIO.ajustar(MEIO_DIA);
        repositorio.deleteAll();
        RedisDeTeste.limpar(redis);
    }

    /**
     * 3 criações passam, com o RateLimit-Remaining descendo 2, 1, 0. A 4ª recebe 429 em Problem Details, com
     * Retry-After, e o link NÃO é gravado.
     */
    @Test
    void quartaCriacaoNoMesmoMinutoRecebe429() throws Exception {
        criar("203.0.113.1").andExpect(status().isOk())
                .andExpect(header().string("RateLimit-Limit", "3"))
                .andExpect(header().string("RateLimit-Remaining", "2"));
        criar("203.0.113.1").andExpect(header().string("RateLimit-Remaining", "1"));
        criar("203.0.113.1").andExpect(header().string("RateLimit-Remaining", "0"));

        criar("203.0.113.1")
                .andExpect(status().isTooManyRequests()) // 429
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Retry-After", "60"))
                .andExpect(jsonPath("$.detail").value(
                        "Limite de 3 requisições por janela atingido em criar. Tente de novo em 60 s."));

        assertThat(repositorio.count()).isEqualTo(3); // a 4ª foi barrada antes do controller
    }

    /** Cada IP tem o seu contador: esgotar o limite do .1 não atrapalha o .2. */
    @Test
    void cadaIpTemOSeuLimite() throws Exception {
        for (int i = 0; i < 3; i++) {
            criar("203.0.113.1");
        }
        criar("203.0.113.1").andExpect(status().isTooManyRequests());

        criar("203.0.113.2").andExpect(status().isOk());
    }

    /** Os grupos são separados: quem esgotou as criações ainda pode abrir links. */
    @Test
    void esgotarCriarNaoBloqueiaAbrir() throws Exception {
        for (int i = 0; i < 4; i++) {
            criar("203.0.113.1");
        }

        mvc.perform(get("/NaoTem1").with(doIp("203.0.113.1")))
                .andExpect(status().isNotFound()) // 404, e não 429: o grupo "abrir" está intacto
                .andExpect(header().string("RateLimit-Limit", "5"));
    }

    /**
     * Quem chuta códigos também gasta o limite: 5 GETs de códigos que não existem (404) e o 6º já é 429.
     * É o freio contra quem tenta adivinhar links alheios por força bruta.
     */
    @Test
    void chutarCodigosGastaOLimite() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/Chute0" + i).with(doIp("203.0.113.9"))).andExpect(status().isNotFound());
        }

        mvc.perform(get("/Chute05").with(doIp("203.0.113.9"))).andExpect(status().isTooManyRequests());
    }

    /** O Retry-After diz quanto falta para a janela virar: às 12:00:20 faltam 40 s. */
    @Test
    void retryAfterDizQuantoFaltaParaAJanelaVirar() throws Exception {
        RELOGIO.avancar(Duration.ofSeconds(20));
        for (int i = 0; i < 3; i++) {
            criar("203.0.113.1");
        }

        criar("203.0.113.1")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "40"))
                .andExpect(header().string("RateLimit-Reset", "40"));
    }

    /** Virou a janela (12:01:00), a chave é outra e o contador começa do zero: volta a passar. */
    @Test
    void naJanelaSeguinteVoltaAPassar() throws Exception {
        for (int i = 0; i < 3; i++) {
            criar("203.0.113.1");
        }
        criar("203.0.113.1").andExpect(status().isTooManyRequests());

        RELOGIO.avancar(Duration.ofMinutes(1));

        criar("203.0.113.1")
                .andExpect(status().isOk())
                .andExpect(header().string("RateLimit-Remaining", "2"));
    }

    /**
     * Olhando dentro do Redis: a chave tem o grupo, o IP e o início da janela em segundos (1798027200 = 12:00:00 UTC
     * de 23/12/2026), o valor é a contagem e o TTL não passa do tamanho da janela (60 s).
     */
    @Test
    void contadorNoRedisTemPrazoDeValidade() throws Exception {
        criar("203.0.113.1");
        criar("203.0.113.1");

        String chave = "limite:criar:203.0.113.1:1798027200";
        assertThat(redis.opsForValue().get(chave)).isEqualTo("2");
        assertThat(redis.getExpire(chave)).isBetween(55L, 60L);
    }

    /** O actuator fica de fora do limite: o monitoramento consulta o tempo todo e não pode levar 429. */
    @Test
    void actuatorNaoTemLimite() throws Exception {
        for (int i = 0; i < 20; i++) {
            mvc.perform(get("/actuator/health").with(doIp("203.0.113.1")))
                    .andExpect(status().isOk())
                    .andExpect(header().doesNotExist("RateLimit-Limit"));
        }
    }

    /** POST /shorten-url vindo do IP informado. */
    private ResultActions criar(String ip) throws Exception {
        return mvc.perform(post("/shorten-url")
                .with(doIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\": \"https://exemplo.com\"}"));
    }

    /**
     * {@code RequestPostProcessor}: um "ajuste" aplicado na requisição de mentira antes de ela ser enviada.
     * Aqui troca o IP de origem. Ex.: {@code get("/abc12").with(doIp("203.0.113.1"))}.
     */
    private static RequestPostProcessor doIp(String ip) {
        return requisicao -> {
            requisicao.setRemoteAddr(ip);
            return requisicao;
        };
    }
}
