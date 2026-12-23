package io.github.gabrielmartins7.encurtador.controller;

import io.github.gabrielmartins7.encurtador.RedisDeTeste;
import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Teste de integração do POST /shorten-url: aplicação inteira + PostgreSQL e Redis reais (Testcontainers).
 *
 * <ul>
 *   <li>{@code @SpringBootTest}: sobe o contexto completo do Spring, como em produção.</li>
 *   <li>{@code @AutoConfigureMockMvc}: dá um {@link MockMvc}, que faz requisições HTTP de mentira direto no
 *       Spring, sem abrir porta de rede. Rápido e com acesso a status, headers e JSON.</li>
 *   <li>{@code @Import(TestcontainersConfiguration.class)}: sobe os contêineres e liga o Spring a eles.</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EncurtarApiTest {

    /** "Agora" congelado: 23/12/2026 12:00 UTC. Com validade de 30 dias, o link vence em 22/01/2027 12:00 UTC. */
    private static final Instant AGORA = Instant.parse("2026-12-23T12:00:00Z");

    /**
     * {@code @TestBean} troca o bean "relogio" da aplicação (o Clock.systemUTC() do RelogioConfig) pelo que o
     * método estático de mesmo nome devolve. Assim a data de expiração é previsível no teste.
     */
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

    /**
     * Começa cada teste com a tabela e o Redis vazios: um teste não interfere no outro. O Redis precisa ser limpo
     * por causa do limite de 10 POSTs por minuto por IP (etapa 8): com o relógio parado, os POSTs de todos os
     * testes cairiam na mesma janela e logo daria 429.
     */
    @BeforeEach
    void limpar() {
        repositorio.deleteAll();
        RedisDeTeste.limpar(redis);
    }

    /**
     * Caminho feliz. Envia {"url": "https://backendbrasil.com.br"} e espera:
     * 200, {"url": "http://localhost:8080/XXXXXXX", "expiraEm": "2027-01-22T12:00:00Z"} e a linha no banco.
     */
    @Test
    void encurtaUrlValida() throws Exception {
        postar("{\"url\": \"https://backendbrasil.com.br\"}")
                .andExpect(status().isOk())
                // jsonPath lê um campo do JSON da resposta. "$.url" = campo "url" na raiz.
                // Regex: a url-base seguida de "/" e de 7 letras ou números.
                .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.matchesPattern(
                        "http://localhost:8080/[A-Za-z0-9]{7}")))
                .andExpect(jsonPath("$.expiraEm").value("2027-01-22T12:00:00Z"));

        // Confere direto no banco: exatamente 1 link, com a URL original e as datas certas.
        var links = repositorio.findAll();
        assertThat(links).hasSize(1);
        var link = links.getFirst();
        assertThat(link.getUrlOriginal()).isEqualTo("https://backendbrasil.com.br");
        assertThat(link.getCriadoEm()).isEqualTo(AGORA);
        assertThat(Duration.between(link.getCriadoEm(), link.getExpiraEm())).isEqualTo(Duration.ofDays(30));
    }

    /** A mesma URL encurtada duas vezes gera dois códigos diferentes (é sorteio, não hash da URL). */
    @Test
    void mesmaUrlDuasVezesGeraCodigosDiferentes() throws Exception {
        postar("{\"url\": \"https://exemplo.com\"}").andExpect(status().isOk());
        postar("{\"url\": \"https://exemplo.com\"}").andExpect(status().isOk());

        var codigos = repositorio.findAll().stream().map(l -> l.getCodigo()).distinct().toList();
        assertThat(codigos).hasSize(2);
    }

    /** URL com caminho, query e fragmento é aceita e guardada exatamente como veio. */
    @Test
    void guardaAUrlCompletaSemAlterar() throws Exception {
        String longa = "https://www.exemplo.com.br/produtos/123?cor=azul&tamanho=G#avaliacoes";

        postar("{\"url\": \"" + longa + "\"}").andExpect(status().isOk());

        assertThat(repositorio.findAll().getFirst().getUrlOriginal()).isEqualTo(longa);
    }

    /**
     * URLs recusadas pela validação do EncurtarRequest. Cada uma deve voltar 400, em formato Problem Details,
     * com o motivo no campo "erros.url", e NADA deve ser gravado.
     */
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
            "{\"url\": \"\"}",                          // vazia → @NotBlank
            "{}",                                       // sem o campo → @NotBlank
            "{\"url\": \"backendbrasil.com.br\"}",      // sem http → @URL
            "{\"url\": \"ftp://arquivos.com/a.zip\"}",  // protocolo não permitido → regexp do @URL
            "{\"url\": \"javascript:alert(1)\"}",       // tentativa de link malicioso → @URL
            "{\"url\": \"http://\"}"                    // sem host → regexp do @URL
    })
    void recusaUrlInvalida(String corpo) throws Exception {
        postar(corpo)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.erros.url").exists());

        assertThat(repositorio.count()).isZero();
    }

    /** URL com mais de 2048 caracteres (o tamanho da coluna) volta 400 antes de chegar no banco. */
    @Test
    void recusaUrlLongaDemais() throws Exception {
        String enorme = "https://exemplo.com/" + "a".repeat(2048);

        postar("{\"url\": \"" + enorme + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.erros.url").value("a url pode ter no máximo 2048 caracteres"));
    }

    /** Corpo que não é JSON volta 400 pelo outro handler (HttpMessageNotReadableException). */
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"abc", "{\"url\": ", ""})
    void recusaCorpoQueNaoEJson(String corpo) throws Exception {
        postar(corpo)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("O corpo da requisição não é um JSON válido"));
    }

    /** Atalho: POST /shorten-url com o corpo informado e Content-Type JSON. */
    private ResultActions postar(String corpo) throws Exception {
        return mvc.perform(post("/shorten-url").contentType(MediaType.APPLICATION_JSON).content(corpo));
    }
}
