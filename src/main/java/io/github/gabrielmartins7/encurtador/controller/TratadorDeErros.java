package io.github.gabrielmartins7.encurtador.controller;

import io.github.gabrielmartins7.encurtador.limite.Consumo;
import io.github.gabrielmartins7.encurtador.limite.LimiteExcedidoException;
import io.github.gabrielmartins7.encurtador.service.CodigoIndisponivelException;
import io.github.gabrielmartins7.encurtador.service.LinkNaoEncontradoException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;
import java.util.TreeMap;

/**
 * Transforma exceções em respostas HTTP, num lugar só, para todos os controllers.
 *
 * <p>Diferente do projeto 1 (que respondia sem corpo, como o desafio pedia), aqui o erro volta no formato
 * <b>Problem Details</b> (RFC 9457), o padrão da web para erros de API, que o Spring suporta com
 * {@link ProblemDetail}. A resposta sai com {@code Content-Type: application/problem+json}. Exemplo de 400:
 * <pre>
 * {
 *   "type": "about:blank",
 *   "title": "Bad Request",
 *   "status": 400,
 *   "detail": "Dados inválidos",
 *   "instance": "/shorten-url",
 *   "erros": { "url": "a url deve começar com http:// ou https://" }
 * }
 * </pre>
 */
@RestControllerAdvice
public class TratadorDeErros {

    private static final Logger log = LoggerFactory.getLogger(TratadorDeErros.class);

    /** Falhou o {@code @Valid}: campo vazio, URL sem http, URL longa demais. Responde 400 com o motivo por campo. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail dadosInvalidos(MethodArgumentNotValidException erro) {
        // TreeMap deixa os campos em ordem alfabética: a resposta sai sempre igual, bom para testes.
        Map<String, String> erros = new TreeMap<>();
        erro.getBindingResult().getFieldErrors()
                .forEach(campo -> erros.put(campo.getField(), campo.getDefaultMessage()));

        var problema = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Dados inválidos");
        problema.setProperty("erros", erros); // campo extra, além dos padrão do RFC
        log.warn("Pedido recusado (400): {}", erros);
        return problema;
    }

    /** O corpo não é JSON (ex.: "abc", JSON cortado, corpo vazio). Responde 400. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail jsonInvalido(HttpMessageNotReadableException erro) {
        log.warn("JSON ilegivel (400): {}", erro.getMostSpecificCause().getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "O corpo da requisição não é um JSON válido");
    }

    /**
     * GET /{codigo} com código que não existe ou link vencido. Responde 404 com o motivo no "detail". Ex.:
     * <pre>
     * {"status": 404, "title": "Not Found", "detail": "O link aZ3k9Qx expirou em 2027-01-22T12:00:00Z", ...}
     * </pre>
     * Log em INFO, não WARN: link velho ou digitado errado é rotina, não problema do sistema.
     */
    @ExceptionHandler(LinkNaoEncontradoException.class)
    public ProblemDetail linkNaoEncontrado(LinkNaoEncontradoException erro) {
        log.info("404: {}", erro.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, erro.getMessage());
    }

    /**
     * Nenhuma rota casou com o caminho. Ex.: {@code /ab} (curto demais para ser código), {@code /abc-def}
     * (tem hífen), {@code /favicon.ico}. Sem este handler o Spring responderia 404 num JSON de outro formato;
     * com ele, todo 404 da API tem a mesma cara (Problem Details).
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ProblemDetail rotaInexistente(NoResourceFoundException erro) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Nada encontrado em /" + erro.getResourcePath());
    }

    /**
     * O IP passou do limite (lançada pelo LimiteInterceptor). Responde <b>429 Too Many Requests</b>:
     * <pre>
     * HTTP/1.1 429
     * Retry-After: 40
     * RateLimit-Limit: 10
     * RateLimit-Remaining: 0
     * {"status": 429, "title": "Too Many Requests",
     *  "detail": "Limite de 10 requisições por janela atingido em criar. Tente de novo em 40 s.", ...}
     * </pre>
     * O {@code Retry-After} é o header padrão do HTTP para "volte daqui a N segundos". Clientes bem-feitos (e
     * bibliotecas de retry) esperam esse tempo em vez de insistir. Devolvemos {@code ResponseEntity} (e não só o
     * {@code ProblemDetail}) para conseguir pôr headers na resposta.
     */
    @ExceptionHandler(LimiteExcedidoException.class)
    public ResponseEntity<ProblemDetail> limiteExcedido(LimiteExcedidoException erro) {
        Consumo consumo = erro.getConsumo();
        log.info("429: {}", erro.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(consumo.segundosParaZerar()))
                .header("RateLimit-Limit", String.valueOf(consumo.limite()))
                .header("RateLimit-Remaining", "0")
                .header("RateLimit-Reset", String.valueOf(consumo.segundosParaZerar()))
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, erro.getMessage()));
    }

    /** Todas as tentativas de código colidiram. 503 = "serviço indisponível agora, tente de novo". */
    @ExceptionHandler(CodigoIndisponivelException.class)
    public ProblemDetail semCodigoLivre(CodigoIndisponivelException erro) {
        log.error(erro.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Não foi possível gerar um código agora. Tente novamente.");
    }
}
