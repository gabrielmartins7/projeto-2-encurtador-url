package io.github.gabrielmartins7.encurtador.service;

import java.time.Instant;

/**
 * O código pedido no GET /{codigo} não leva a lugar nenhum. O {@code TratadorDeErros} transforma isto em 404.
 *
 * <p>Dois motivos possíveis, cada um com sua "fábrica" (método estático que cria a exceção com a mensagem certa):
 * <ul>
 *   <li>{@link #inexistente(String)}: nunca existiu um link com esse código.
 *       Mensagem: "Nenhum link com o código naoTem1".</li>
 *   <li>{@link #expirado(String, Instant)}: existiu, mas venceu.
 *       Mensagem: "O link aZ3k9Qx expirou em 2027-01-22T12:00:00Z".</li>
 * </ul>
 *
 * <p><b>Por que 404 também para o expirado?</b> Para quem clica, o efeito é o mesmo: o link não funciona. O desafio
 * só fala em 404. Uma alternativa válida seria o <b>410 Gone</b> ("existiu e foi removido de vez"), que diz ao
 * Google para tirar a URL do índice mais rápido. A mensagem diferente já mostra o motivo para quem depura.
 *
 * <p>Estende {@code RuntimeException} (exceção "não checada"): quem chama não é obrigado a declarar
 * {@code throws}. O padrão no Spring é deixar a exceção subir até o {@code @RestControllerAdvice}.
 */
public class LinkNaoEncontradoException extends RuntimeException {

    // Construtor privado: só as fábricas abaixo criam a exceção, e assim a mensagem sai sempre no mesmo formato.
    private LinkNaoEncontradoException(String mensagem) {
        super(mensagem);
    }

    /** Ex.: {@code throw LinkNaoEncontradoException.inexistente("naoTem1")}. */
    public static LinkNaoEncontradoException inexistente(String codigo) {
        return new LinkNaoEncontradoException("Nenhum link com o código " + codigo);
    }

    /** Ex.: {@code throw LinkNaoEncontradoException.expirado("aZ3k9Qx", link.getExpiraEm())}. */
    public static LinkNaoEncontradoException expirado(String codigo, Instant expiraEm) {
        return new LinkNaoEncontradoException("O link " + codigo + " expirou em " + expiraEm);
    }
}
