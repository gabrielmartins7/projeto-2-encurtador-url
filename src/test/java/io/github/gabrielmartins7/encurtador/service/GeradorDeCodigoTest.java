package io.github.gabrielmartins7.encurtador.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Teste de unidade puro: sem Spring, sem banco, roda em milissegundos.
 * Cria o gerador com "new" e confere as regras do desafio sobre o código.
 */
class GeradorDeCodigoTest {

    private final GeradorDeCodigo gerador = new GeradorDeCodigo();

    /** Para cada tamanho permitido (5 a 10), o código tem exatamente esse tamanho e só letras e números. */
    @ParameterizedTest(name = "tamanho {0}")
    @ValueSource(ints = {5, 6, 7, 8, 9, 10})
    void geraNoTamanhoPedidoSoComLetrasENumeros(int tamanho) {
        String codigo = gerador.gerar(tamanho);

        assertThat(codigo).hasSize(tamanho);
        // [A-Za-z0-9]+ = um ou mais caracteres, cada um letra maiúscula, minúscula ou dígito. Ex.: "aZ3k9Qx".
        assertThat(codigo).matches("[A-Za-z0-9]+");
    }

    /** Fora de 5..10 é erro de programação (configuração errada), então lança exceção. */
    @ParameterizedTest(name = "tamanho {0}")
    @ValueSource(ints = {0, 4, 11, -1})
    void recusaTamanhoForaDaRegra(int tamanho) {
        assertThatThrownBy(() -> gerador.gerar(tamanho))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("de 5 a 10");
    }

    /**
     * 10 mil códigos de 7 caracteres não devem se repetir: com 3,5 trilhões de combinações, a chance de uma
     * repetição aqui é de cerca de 1 em 70 mil. Também confere que o sorteio usa o alfabeto todo
     * (os 62 símbolos aparecem), e não só uma parte dele, como aconteceria com um bug no nextInt.
     */
    @Test
    void codigosNaoSeRepetemEUsamOAlfabetoTodo() {
        var codigos = new HashSet<String>();
        var simbolosVistos = new HashSet<Character>();

        for (int i = 0; i < 10_000; i++) {
            String codigo = gerador.gerar(7);
            codigos.add(codigo);
            codigo.chars().forEach(c -> simbolosVistos.add((char) c));
        }

        assertThat(codigos).hasSize(10_000);
        assertThat(simbolosVistos).hasSize(GeradorDeCodigo.ALFABETO.length()); // 62
    }
}
