package io.github.gabrielmartins7.encurtador.controller;

import com.jayway.jsonpath.JsonPath;
import io.github.gabrielmartins7.encurtador.RedisDeTeste;
import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.contagem.ContadorDeAcessos;
import io.github.gabrielmartins7.encurtador.model.Link;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import io.github.gabrielmartins7.encurtador.service.LinkService;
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

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Teste de integração do GET /{codigo}: aplicação inteira + PostgreSQL e Redis reais (Testcontainers).
 *
 * <p>A maioria dos testes grava o link direto pelo repositório, com código e datas escolhidos a dedo. Assim dá para
 * montar casos difíceis de provocar pela API, como um link que vence exatamente "agora".
 *
 * <p>Detalhe do {@link MockMvc}: ele NÃO segue redirecionamentos. Isso é ótimo aqui, porque dá para olhar o 302 e o
 * header Location antes de o "navegador" ir embora.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class RedirecionarApiTest {

    /** "Agora" congelado: 23/12/2026 12:00 UTC. */
    private static final Instant AGORA = Instant.parse("2026-12-23T12:00:00Z");

    private static final String DESTINO = "https://backendbrasil.com.br/vagas?cidade=sp";

    /** Troca o Clock da aplicação por um relógio parado em AGORA (mesma técnica do EncurtarApiTest). */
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
    LinkService servico;

    /** Desde a etapa 9 os cliques ficam na memória até o lote ir ao banco; os testes forçam o lote na hora. */
    @Autowired
    ContadorDeAcessos contador;

    @Autowired
    StringRedisTemplate redis;

    /**
     * Começa cada teste com banco E Redis vazios. Sem limpar o Redis, um link que um teste deixou no cache
     * poderia responder no teste seguinte, mesmo depois do deleteAll no banco, e os contadores do limite
     * de requisições somariam entre os testes.
     */
    @BeforeEach
    void limpar() {
        repositorio.deleteAll();
        RedisDeTeste.limpar(redis); // cache e contadores do limite
    }

    /**
     * Caminho feliz: GET /Abc1234 → 302, Location = URL original, Cache-Control: no-store, e o contador vai a 1.
     */
    @Test
    void redirecionaComFoundParaAUrlOriginal() throws Exception {
        gravar("Abc1234", AGORA.plus(Duration.ofDays(30)));

        mvc.perform(get("/Abc1234"))
                .andExpect(status().isFound())                       // 302
                .andExpect(header().string("Location", DESTINO))
                .andExpect(header().string("Cache-Control", "no-store"));

        assertThat(acessosDe("Abc1234")).isEqualTo(1);
    }

    /** Três cliques = três acessos. */
    @Test
    void contaCadaAcesso() throws Exception {
        gravar("Conta01", AGORA.plus(Duration.ofDays(30)));

        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/Conta01")).andExpect(status().isFound());
        }

        assertThat(acessosDe("Conta01")).isEqualTo(3);
    }

    /** Código com formato válido mas que não está no banco → 404 em Problem Details, com o motivo no detail. */
    @Test
    void codigoInexistenteDa404() throws Exception {
        mvc.perform(get("/NaoTem1"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Nenhum link com o código NaoTem1"));
    }

    /**
     * Link que vence exatamente AGORA já não vale (a regra é "agora não é antes do prazo"). Responde 404, NÃO
     * manda Location e NÃO conta o acesso.
     */
    @Test
    void linkQueVenceAgoraNaoRedireciona() throws Exception {
        gravar("Venceu1", AGORA);

        mvc.perform(get("/Venceu1"))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(jsonPath("$.detail").value("O link Venceu1 expirou em 2026-12-23T12:00:00Z"));

        assertThat(acessosDe("Venceu1")).isZero();
    }

    /** O outro lado da fronteira: vence daqui a 1 segundo, então ainda redireciona. */
    @Test
    void linkQueVenceDaquiAUmSegundoAindaRedireciona() throws Exception {
        gravar("Quase01", AGORA.plusSeconds(1));

        mvc.perform(get("/Quase01")).andExpect(status().isFound());
    }

    /**
     * Caminhos que não têm formato de código nem chegam no controller: o padrão da rota ([A-Za-z0-9]{5,10}) recusa e
     * o Spring lança NoResourceFoundException, que o TratadorDeErros também transforma em 404 Problem Details.
     */
    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
            "/ab",            // curto demais (2)
            "/abcdefghijk",   // longo demais (11)
            "/abc-def",       // hífen não faz parte do alfabeto
            "/favicon.ico"    // o navegador pede isto sozinho; o ponto não casa com o padrão
    })
    void caminhoForaDoFormatoDa404(String caminho) throws Exception {
        mvc.perform(get(caminho))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    /**
     * O fluxo de ponta a ponta, como um usuário faria: encurta pelo POST, pega a URL curta da resposta e abre.
     * Ex.: POST devolve "http://localhost:8080/aZ3k9Qx" → GET /aZ3k9Qx → 302 para a URL original.
     */
    @Test
    void encurtaEDepoisAbre() throws Exception {
        String resposta = mvc.perform(post("/shorten-url")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\": \"" + DESTINO + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // JsonPath.read lê um campo de um JSON em texto. Depois URI pega só o caminho: "/aZ3k9Qx".
        String urlCurta = JsonPath.read(resposta, "$.url");
        String caminho = URI.create(urlCurta).getPath();

        mvc.perform(get(caminho))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", DESTINO));
    }

    /**
     * Prova que o contador não perde cliques com acessos ao mesmo tempo (o "lost update" da etapa 5). Desde a etapa 9
     * quem soma é o {@code merge} atômico do ConcurrentHashMap, na memória, e o lote leva o total ao banco.
     *
     * <p>Como funciona:
     * <ol>
     *   <li>cria 50 threads virtuais (Java 21+: threads leves, baratas de criar aos milhares);</li>
     *   <li>todas esperam no {@link CountDownLatch} "largada", como corredores na linha de partida;</li>
     *   <li>{@code largada.countDown()} solta todas juntas, e cada uma chama {@code servico.resolver}.</li>
     * </ol>
     * Se a soma fosse "ler, somar, gravar" sem proteção, o resultado sairia menor que 50. Com o merge atômico,
     * dá 50 sempre.
     */
    @Test
    void acessosSimultaneosNaoSePerdem() throws Exception {
        gravar("Corre01", AGORA.plus(Duration.ofDays(30)));
        int cliques = 50;
        var largada = new CountDownLatch(1);

        // try-with-resources: ao sair do bloco, o executor espera todas as tarefas terminarem (close()).
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < cliques; i++) {
                executor.submit(() -> {
                    largada.await();
                    return servico.resolver("Corre01");
                });
            }
            largada.countDown();
        }

        assertThat(acessosDe("Corre01")).isEqualTo(cliques);
    }

    /** Grava um link com o código e o vencimento escolhidos, criado 30 dias antes do vencimento. */
    private void gravar(String codigo, Instant expiraEm) {
        repositorio.saveAndFlush(new Link(codigo, DESTINO, expiraEm.minus(Duration.ofDays(30)), expiraEm));
    }

    /** Relê o link do banco (não do objeto em memória) para ver o contador de verdade. */
    private long acessosDe(String codigo) {
        contador.descarregar(); // grava os cliques pendentes antes de ler (não espera os 5 s do agendador)
        return repositorio.findByCodigo(codigo).orElseThrow().getAcessos();
    }
}
