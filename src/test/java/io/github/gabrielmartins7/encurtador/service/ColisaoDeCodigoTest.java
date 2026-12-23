package io.github.gabrielmartins7.encurtador.service;

import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Prova que a colisão de código é tratada. Como o sorteio real quase nunca repete, trocamos o gerador por um
 * <b>mock</b> (objeto falso do Mockito) que devolve os códigos que a gente quiser, na ordem que a gente quiser.
 *
 * <p>{@code @MockitoBean} substitui o bean {@link GeradorDeCodigo} da aplicação pelo mock em todo o contexto:
 * o {@link LinkService} recebe o falso sem saber.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ColisaoDeCodigoTest {

    @MockitoBean
    GeradorDeCodigo gerador;

    @Autowired
    MockMvc mvc;

    @Autowired
    LinkRepository repositorio;

    @BeforeEach
    void limparBanco() {
        repositorio.deleteAll();
    }

    /**
     * Cenário: o 1º link recebe "Colid01". No 2º link, o gerador sorteia "Colid01" de novo (colisão!) e só depois
     * "Livre02". O esperado é o 2º link sair com "Livre02", sem erro para o cliente.
     *
     * <p>{@code when(...).thenReturn(a, b, c)}: 1ª chamada devolve a, 2ª devolve b, 3ª devolve c.
     */
    @Test
    void codigoRepetidoFazSortearOutro() throws Exception {
        when(gerador.gerar(anyInt())).thenReturn("Colid01", "Colid01", "Livre02");

        encurtar().andExpect(jsonPath("$.url").value("http://localhost:8080/Colid01"));
        encurtar().andExpect(jsonPath("$.url").value("http://localhost:8080/Livre02"));

        assertThat(repositorio.count()).isEqualTo(2);
        verify(gerador, times(3)).gerar(7); // sorteou 3 vezes ao todo, sempre com tamanho 7
    }

    /**
     * Cenário: o gerador está "quebrado" e só devolve um código que já existe. Depois de 5 tentativas
     * (encurtador.tentativas) a API desiste e responde 503, em vez de entrar num laço infinito.
     */
    @Test
    void desisteDepoisDasTentativasERespondeServicoIndisponivel() throws Exception {
        when(gerador.gerar(anyInt())).thenReturn("Sempre1");
        encurtar().andExpect(status().isOk()); // o 1º grava "Sempre1"

        encurtar()
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));

        verify(gerador, times(1 + 5)).gerar(7); // 1 do primeiro link + 5 tentativas do segundo
        assertThat(repositorio.count()).isEqualTo(1);
    }

    private org.springframework.test.web.servlet.ResultActions encurtar() throws Exception {
        return mvc.perform(post("/shorten-url")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\": \"https://exemplo.com\"}"));
    }
}
