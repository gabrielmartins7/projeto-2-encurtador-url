package io.github.gabrielmartins7.encurtador.service;

/**
 * Lançada quando todas as tentativas de sortear um código livre esbarram em códigos que já existem.
 *
 * <p>Com 3,5 trilhões de combinações isso praticamente não acontece. Se acontecer com frequência,
 * é sinal de que a tabela está enchendo e está na hora de aumentar o {@code encurtador.tamanho-codigo}.
 * O {@code TratadorDeErros} transforma esta exceção em HTTP 503 (Service Unavailable): "tente de novo".
 */
public class CodigoIndisponivelException extends RuntimeException {

    public CodigoIndisponivelException(int tentativas) {
        super("Nenhum código livre depois de " + tentativas + " tentativas");
    }
}
