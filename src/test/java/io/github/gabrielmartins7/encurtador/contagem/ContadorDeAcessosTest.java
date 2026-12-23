package io.github.gabrielmartins7.encurtador.contagem;

import io.github.gabrielmartins7.encurtador.cache.CacheDeLinks;
import io.github.gabrielmartins7.encurtador.service.LinkResolvido;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Teste de <b>unidade</b> do {@link ContadorDeAcessos}: sem Spring, sem banco, sem Redis. Roda em milissegundos.
 *
 * <p>O banco ({@code JdbcTemplate}) e o cache ({@code CacheDeLinks}) são <b>mocks</b> do Mockito: objetos falsos
 * criados com {@code mock(Classe.class)}. Por padrão eles não fazem nada e devolvem vazio; com
 * {@code when(...).thenReturn(...)} dizemos o que devolver e com {@code verify(...)} conferimos como foram chamados.
 * Assim dá para simular coisas difíceis de provocar de verdade, como o banco cair no meio do lote.
 *
 * <p>Diferença para o {@code @MockitoBean} da etapa 4: lá o mock substituía um bean dentro do Spring. Aqui não tem
 * Spring nenhum; criamos o objeto com {@code new} e entregamos os mocks no construtor. Esse é outro benefício da
 * injeção pelo construtor: a classe é testável sem framework.
 */
class ContadorDeAcessosTest {

    private static final LinkResolvido LINK_A = link(42L, "aZ3k9Qx");
    private static final LinkResolvido LINK_B = link(43L, "bW4m2Ty");

    private JdbcTemplate jdbc;
    private CacheDeLinks cache;
    private SimpleMeterRegistry metricas; // um registro de métricas em memória, próprio para testes
    private ContadorDeAcessos contador;

    @BeforeEach
    void criar() {
        jdbc = mock(JdbcTemplate.class);
        cache = mock(CacheDeLinks.class);
        metricas = new SimpleMeterRegistry();
        contador = new ContadorDeAcessos(jdbc, cache, metricas);
    }

    /**
     * 3 cliques no A e 2 no B ficam na memória (5 pendentes). O descarregar manda UM lote com dois UPDATEs:
     * {@code acessos + 3 WHERE id = 42} e {@code acessos + 2 WHERE id = 43}.
     */
    @Test
    void acumulaNaMemoriaEMandaUmLoteSo() {
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{1, 1}); // as 2 linhas existem

        contador.registrar(LINK_A);
        contador.registrar(LINK_A);
        contador.registrar(LINK_A);
        contador.registrar(LINK_B);
        contador.registrar(LINK_B);
        assertThat(contador.cliquesPendentes()).isEqualTo(5);

        assertThat(contador.descarregar()).isEqualTo(5);
        assertThat(contador.cliquesPendentes()).isZero();

        // argThat inspeciona o argumento recebido: a lista de parâmetros do lote, em qualquer ordem.
        verify(jdbc).batchUpdate(eq("UPDATE link SET acessos = acessos + ? WHERE id = ?"),
                org.mockito.ArgumentMatchers.<List<Object[]>>argThat(lote ->
                        lote.size() == 2
                        && lote.stream().anyMatch(p -> p[0].equals(3L) && p[1].equals(42L))
                        && lote.stream().anyMatch(p -> p[0].equals(2L) && p[1].equals(43L))));
    }

    /** Sem cliques, o agendador roda e nem fala com o banco. */
    @Test
    void semCliquesNaoVaiAoBanco() {
        assertThat(contador.descarregar()).isZero();
        verifyNoInteractions(jdbc);
    }

    /**
     * O banco cai no meio do lote: os 3 cliques voltam para a fila em vez de sumir. No ciclo seguinte, com o banco de
     * volta, eles vão junto com o clique que chegou nesse meio-tempo (3 + 1 = 4).
     */
    @Test
    void bancoForaDevolveOsCliquesParaAFila() {
        when(jdbc.batchUpdate(anyString(), anyList()))
                .thenThrow(new DataAccessResourceFailureException("banco fora do ar")) // 1ª chamada falha
                .thenReturn(new int[]{1});                                           // 2ª funciona
        for (int i = 0; i < 3; i++) {
            contador.registrar(LINK_A);
        }

        assertThat(contador.descarregar()).isZero();
        assertThat(contador.cliquesPendentes()).isEqualTo(3);

        contador.registrar(LINK_A);
        assertThat(contador.descarregar()).isEqualTo(4);
        assertThat(contador.cliquesPendentes()).isZero();
    }

    /** UPDATE alterou 0 linhas = o link foi apagado. Os cliques são descartados e o link sai do cache. */
    @Test
    void linkApagadoDescartaOsCliquesETiraDoCache() {
        when(jdbc.batchUpdate(anyString(), anyList())).thenReturn(new int[]{0});
        contador.registrar(LINK_A);
        contador.registrar(LINK_A);

        assertThat(contador.descarregar()).isZero();

        verify(cache).remover("aZ3k9Qx");
        assertThat(metricas.counter("encurtador.contagem", "resultado", "descartado").count()).isEqualTo(2);
    }

    /**
     * O teste mais importante: 20 threads clicando 500 vezes cada (10.000 cliques) ENQUANTO outra thread descarrega
     * sem parar. No fim, a soma de tudo que foi para o "banco" tem que ser exatamente 10.000: nenhum clique perdido
     * na corrida entre o {@code merge} (quem clica) e o {@code remove} (quem descarrega), e nenhum contado duas vezes.
     *
     * <p>O mock do JdbcTemplate faz o papel do banco: soma em {@code totalNoBanco} o valor de cada UPDATE recebido.
     */
    @Test
    void cliquesSimultaneosComDescargaRodandoNaoSePerdem() throws Exception {
        var totalNoBanco = new AtomicLong();
        when(jdbc.batchUpdate(anyString(), anyList())).thenAnswer(chamada -> {
            List<Object[]> lote = chamada.getArgument(1);
            lote.forEach(parametros -> totalNoBanco.addAndGet((Long) parametros[0]));
            int[] linhas = new int[lote.size()];
            java.util.Arrays.fill(linhas, 1);
            return linhas;
        });

        int threads = 20;
        int cliquesPorThread = 500;
        var largada = new CountDownLatch(1);
        var cliquesAcabaram = new AtomicBoolean(false);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            // A "thread do agendador": descarrega em loop até os cliques acabarem.
            var descarga = executor.submit(() -> {
                largada.await();
                while (!cliquesAcabaram.get()) {
                    contador.descarregar();
                }
                return null;
            });

            // As threads que clicam, alternando entre os dois links.
            var cliques = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int t = 0; t < threads; t++) {
                cliques.add(executor.submit(() -> {
                    largada.await();
                    for (int i = 0; i < cliquesPorThread; i++) {
                        contador.registrar(i % 2 == 0 ? LINK_A : LINK_B);
                    }
                    return null;
                }));
            }

            largada.countDown();                       // todo mundo começa junto
            for (var clique : cliques) {
                clique.get();                          // espera cada thread de clique terminar
            }
            cliquesAcabaram.set(true);
            descarga.get();
        }
        contador.descarregar(); // o que sobrou depois da última volta do loop

        assertThat(totalNoBanco.get()).isEqualTo((long) threads * cliquesPorThread); // 10.000
        assertThat(contador.cliquesPendentes()).isZero();
    }

    private static LinkResolvido link(Long id, String codigo) {
        return new LinkResolvido(id, codigo, "https://exemplo.com", Instant.parse("2027-01-22T12:00:00Z"));
    }
}
