package io.github.gabrielmartins7.encurtador.limite;

/**
 * O resultado de "gastar" uma requisição do limite de um IP.
 *
 * <p>Exemplos com limite 10 por minuto, às 12:00:20:
 * <pre>
 *   3ª requisição do minuto  → Consumo[permitido=true,  limite=10, restantes=7, segundosParaZerar=40]
 *   11ª requisição do minuto → Consumo[permitido=false, limite=10, restantes=0, segundosParaZerar=40]
 *   Redis fora do ar         → Consumo[permitido=true,  limite=10, restantes=10, segundosParaZerar=0] (libera)
 * </pre>
 * Os números viram os headers da resposta: {@code RateLimit-Limit: 10}, {@code RateLimit-Remaining: 7},
 * {@code RateLimit-Reset: 40} e, no 429, {@code Retry-After: 40}.
 *
 * @param permitido         {@code true} = pode seguir; {@code false} = responder 429.
 * @param limite            quantas requisições a janela permite.
 * @param restantes         quantas ainda cabem nesta janela (nunca negativo).
 * @param segundosParaZerar quanto falta para a janela virar e o contador zerar.
 */
public record Consumo(boolean permitido, int limite, int restantes, long segundosParaZerar) {

    /** Usado quando o Redis está fora: deixa passar e não informa contagem (não sabemos). */
    static Consumo liberadoSemContagem(int limite) {
        return new Consumo(true, limite, limite, 0);
    }
}
