package io.github.gabrielmartins7.encurtador.limite;

/**
 * O IP passou do limite da janela. O {@code TratadorDeErros} transforma isto em <b>429 Too Many Requests</b>, com o
 * header {@code Retry-After} dizendo em quantos segundos tentar de novo.
 *
 * <p>Ex.: {@code new LimiteExcedidoException("criar", consumo)} → mensagem
 * "Limite de 10 requisições por janela atingido em criar. Tente de novo em 40 s."
 */
public class LimiteExcedidoException extends RuntimeException {

    private final transient Consumo consumo; // transient: exceções são serializáveis, o record não precisa ir junto

    public LimiteExcedidoException(String grupo, Consumo consumo) {
        super("Limite de " + consumo.limite() + " requisições por janela atingido em " + grupo
                + ". Tente de novo em " + consumo.segundosParaZerar() + " s.");
        this.consumo = consumo;
    }

    public Consumo getConsumo() {
        return consumo;
    }
}
