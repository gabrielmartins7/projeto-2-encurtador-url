package io.github.gabrielmartins7.encurtador.repository;

import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.model.Link;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Testes da camada de banco: repositório + tabela + restrições da migração V1.
 *
 * <ul>
 *   <li>{@code @DataJpaTest}: sobe SÓ a parte de JPA do Spring (entidades, repositórios, Flyway). Sem controllers,
 *       sem services. Mais rápido que o {@code @SpringBootTest}.</li>
 *   <li>{@code @AutoConfigureTestDatabase(replace = NONE)}: por padrão o {@code @DataJpaTest} troca o banco por um
 *       H2 em memória. O NONE diz "não troque": queremos o PostgreSQL de verdade, porque as restrições (CHECK com
 *       regex, índice único) são do PostgreSQL e o H2 se comporta diferente.</li>
 *   <li>{@code @Import(TestcontainersConfiguration.class)}: sobe o contêiner postgres:18 e liga o Spring nele.</li>
 * </ul>
 *
 * <p>Cada teste roda numa transação que é <b>desfeita</b> no fim (rollback). Por isso um teste não enxerga o que o
 * outro gravou, sem precisar de {@code deleteAll}.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class LinkRepositoryTest {

    private static final Instant AGORA = Instant.parse("2026-12-23T12:00:00Z");

    @Autowired
    LinkRepository repositorio;

    /**
     * O "gerente" das entidades do JPA. Aqui só usamos o {@code clear()}, que esvazia a memória dele (o chamado
     * contexto de persistência) e força a próxima leitura a ir ao banco. Veja o teste {@link #somaAcessoNoBanco()}.
     */
    @Autowired
    EntityManager gerenciador;

    /** Grava e lê de volta. O id foi gerado pelo banco (IDENTITY) e o contador começou em 0. */
    @Test
    void salvaEBuscaPeloCodigo() {
        repositorio.saveAndFlush(link("Abc12"));

        var encontrado = repositorio.findByCodigo("Abc12");

        assertThat(encontrado).isPresent();
        assertThat(encontrado.get().getId()).isNotNull();
        assertThat(encontrado.get().getUrlOriginal()).isEqualTo("https://exemplo.com/pagina");
        assertThat(encontrado.get().getAcessos()).isZero();
    }

    /** Código que não existe → Optional vazio (e não null, nem exceção). */
    @Test
    void codigoInexistenteVoltaVazio() {
        assertThat(repositorio.findByCodigo("nada0")).isEmpty();
    }

    /**
     * A 2ª barreira contra colisão do LinkService: o índice único uk_link_codigo recusa o segundo INSERT com o
     * mesmo código. O Spring traduz o erro do PostgreSQL (SQLState 23505) para DataIntegrityViolationException.
     */
    @Test
    void indiceUnicoBarraCodigoRepetido() {
        repositorio.saveAndFlush(link("Repet1"));

        assertThatThrownBy(() -> repositorio.saveAndFlush(link("Repet1")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_link_codigo");
    }

    /**
     * O CHECK ck_link_codigo ({@code codigo ~ '^[A-Za-z0-9]{5,10}$'}) é a última defesa: mesmo que o Java tivesse
     * um bug e gerasse "ab-12", o banco recusaria.
     */
    @Test
    void bancoRecusaCodigoForaDaRegra() {
        assertThatThrownBy(() -> repositorio.saveAndFlush(link("ab-12")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_link_codigo");
    }

    /** No PostgreSQL, "AbCdE" e "abcde" são códigos diferentes. Isso dobra (e muito) as combinações possíveis. */
    @Test
    void codigoDiferenciaMaiusculaDeMinuscula() {
        repositorio.saveAndFlush(link("AbCdE"));

        assertThat(repositorio.existsByCodigo("AbCdE")).isTrue();
        assertThat(repositorio.existsByCodigo("abcde")).isFalse();
    }

    /** A fronteira do vencimento: 1 segundo antes vale, no instante exato já venceu. */
    @Test
    void expiraNoInstanteDoPrazo() {
        var link = link("Prazo1");

        assertThat(link.expirouEm(AGORA.plus(Duration.ofDays(30)).minusSeconds(1))).isFalse();
        assertThat(link.expirouEm(AGORA.plus(Duration.ofDays(30)))).isTrue();
    }

    /**
     * {@code somarAcesso} faz o UPDATE direto no banco, por fora dos objetos que o JPA tem em memória.
     *
     * <p>Pegadinha que este teste mostra: sem o {@code gerenciador.clear()}, o {@code findByCodigo} devolveria o
     * MESMO objeto que já estava na memória do JPA, ainda com acessos = 0, porque o JPA não sabe que o banco mudou.
     * O {@code clear()} joga a memória fora e a leitura seguinte vem do banco, com o valor certo.
     */
    @Test
    void somaAcessoNoBanco() {
        Long id = repositorio.saveAndFlush(link("Soma01")).getId();

        assertThat(repositorio.somarAcesso(id)).isEqualTo(1); // 1 linha alterada
        repositorio.somarAcesso(id);
        gerenciador.clear();

        assertThat(repositorio.findByCodigo("Soma01").orElseThrow().getAcessos()).isEqualTo(2);
    }

    /** id que não existe: o UPDATE não acha linha nenhuma e devolve 0, sem erro. */
    @Test
    void somarAcessoDeIdInexistenteNaoAlteraNada() {
        assertThat(repositorio.somarAcesso(999_999L)).isZero();
    }

    /** Link de exemplo: criado em AGORA, vence em 30 dias. */
    private static Link link(String codigo) {
        return new Link(codigo, "https://exemplo.com/pagina", AGORA, AGORA.plus(Duration.ofDays(30)));
    }
}
