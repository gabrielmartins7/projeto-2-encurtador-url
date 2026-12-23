package io.github.gabrielmartins7.encurtador.dto;

import java.time.Instant;

/**
 * Resposta do POST /shorten-url.
 *
 * <p>Exemplo:
 * <pre>
 * {
 *   "url": "http://localhost:8080/aZ3k9Qx",
 *   "expiraEm": "2027-01-22T12:00:00Z"
 * }
 * </pre>
 *
 * <p>O enunciado pede só o "url". O "expiraEm" é um extra: o cliente fica sabendo até quando o link vale.
 * Acrescentar campo numa resposta JSON não quebra quem só lê o "url".
 */
public record EncurtarResponse(String url, Instant expiraEm) {
}
