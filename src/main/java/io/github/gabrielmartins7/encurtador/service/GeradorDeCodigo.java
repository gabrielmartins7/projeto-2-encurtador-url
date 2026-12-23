package io.github.gabrielmartins7.encurtador.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * Sorteia o código curto do link, só com letras e números (Base62).
 *
 * <p><b>Base62</b> = os 62 símbolos 0-9, A-Z e a-z. Com 7 caracteres há 62^7 ≈ 3,5 trilhões de combinações.
 * Exemplos de saída: {@code "aZ3k9Qx"}, {@code "0bF7LmP"}, {@code "Qq81zXc"}.
 *
 * <p><b>Por que sorteio, e não outra estratégia?</b>
 * <ul>
 *   <li><b>Sequência + Base62</b> (id 1 → "1", id 125 → "21"...): curto e sem colisão, mas previsível.
 *       Quem recebe o link "21" tenta "22", "23"... e lê os links dos outros.</li>
 *   <li><b>Hash da URL</b> (MD5/SHA cortado em 7 caracteres): a mesma URL sempre gera o mesmo código e,
 *       por cortar o hash, duas URLs diferentes podem colidir do mesmo jeito.</li>
 *   <li><b>Sorteio</b> (este): imprevisível. A colisão é rara e é tratada no {@link LinkService} com nova
 *       tentativa, e o índice único do banco é a garantia final.</li>
 * </ul>
 *
 * <p><b>Por que {@link SecureRandom} e não {@code Random}?</b> O {@code Random} comum é previsível: quem vê
 * alguns códigos consegue calcular os próximos. O {@code SecureRandom} usa uma fonte criptográfica.
 *
 * <p>É um bean separado ({@code @Component}) para os testes conseguirem trocá-lo por um falso que devolve
 * sempre o mesmo código e, assim, provocar uma colisão de propósito.
 */
@Component
public class GeradorDeCodigo {

    /** Os 62 símbolos permitidos. A posição de cada um é o "dígito" sorteado. */
    static final String ALFABETO = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";

    // Um SecureRandom por instância é seguro para várias threads ao mesmo tempo.
    private final SecureRandom aleatorio = new SecureRandom();

    /**
     * Sorteia um código com {@code tamanho} caracteres.
     *
     * <p>Exemplo: {@code gerar(7)} → {@code "aZ3k9Qx"}; {@code gerar(5)} → {@code "Q8fz1"}.
     *
     * @throws IllegalArgumentException se o tamanho estiver fora da regra do desafio (5 a 10).
     */
    public String gerar(int tamanho) {
        if (tamanho < 5 || tamanho > 10) {
            throw new IllegalArgumentException("O código deve ter de 5 a 10 caracteres, veio " + tamanho);
        }
        var codigo = new StringBuilder(tamanho);
        for (int i = 0; i < tamanho; i++) {
            // nextInt(62) devolve de 0 a 61, com a mesma chance para cada número.
            // Ex.: 0 → '0', 10 → 'A', 36 → 'a', 61 → 'z'.
            codigo.append(ALFABETO.charAt(aleatorio.nextInt(ALFABETO.length())));
        }
        return codigo.toString();
    }
}
