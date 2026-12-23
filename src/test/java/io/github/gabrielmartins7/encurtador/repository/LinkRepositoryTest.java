package io.github.gabrielmartins7.encurtador.repository;

import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.model.Link;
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
 * Roda contra um PostgreSQL 18 de verdade (Testcontainers), com as migrações do Flyway aplicadas.
 * Cada teste roda numa transação que é desfeita no fim, então um não enxerga os dados do outro.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class LinkRepositoryTest {

    private static final Instant AGORA = Instant.parse("2026-12-23T12:00:00Z");

    @Autowired
    LinkRepository repositorio;

    @Test
    void salvaEBuscaPeloCodigo() {
        repositorio.saveAndFlush(link("Abc12"));

        var encontrado = repositorio.findByCodigo("Abc12");

        assertThat(encontrado).isPresent();
        assertThat(encontrado.get().getId()).isNotNull();
        assertThat(encontrado.get().getUrlOriginal()).isEqualTo("https://exemplo.com/pagina");
        assertThat(encontrado.get().getAcessos()).isZero();
    }

    @Test
    void codigoInexistenteVoltaVazio() {
        assertThat(repositorio.findByCodigo("nada0")).isEmpty();
    }

    @Test
    void indiceUnicoBarraCodigoRepetido() {
        repositorio.saveAndFlush(link("Repet1"));

        assertThatThrownBy(() -> repositorio.saveAndFlush(link("Repet1")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_link_codigo");
    }

    @Test
    void bancoRecusaCodigoForaDaRegra() {
        assertThatThrownBy(() -> repositorio.saveAndFlush(link("ab-12")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_link_codigo");
    }

    @Test
    void codigoDiferenciaMaiusculaDeMinuscula() {
        repositorio.saveAndFlush(link("AbCdE"));

        assertThat(repositorio.existsByCodigo("AbCdE")).isTrue();
        assertThat(repositorio.existsByCodigo("abcde")).isFalse();
    }

    @Test
    void expiraNoInstanteDoPrazo() {
        var link = link("Prazo1");

        assertThat(link.expirouEm(AGORA.plus(Duration.ofDays(30)).minusSeconds(1))).isFalse();
        assertThat(link.expirouEm(AGORA.plus(Duration.ofDays(30)))).isTrue();
    }

    private static Link link(String codigo) {
        return new Link(codigo, "https://exemplo.com/pagina", AGORA, AGORA.plus(Duration.ofDays(30)));
    }
}
