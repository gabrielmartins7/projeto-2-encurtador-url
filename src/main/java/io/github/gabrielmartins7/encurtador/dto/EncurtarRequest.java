package io.github.gabrielmartins7.encurtador.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.URL;

/**
 * Corpo do POST /shorten-url. O nome do campo ("url") segue o enunciado do desafio.
 *
 * <p>Exemplo válido:
 * <pre>{ "url": "https://backendbrasil.com.br" }</pre>
 *
 * <p>Exemplos recusados com 400, e qual regra recusa:
 * <ul>
 *   <li>{@code {}} ou {@code {"url": ""}} → {@code @NotBlank}</li>
 *   <li>{@code {"url": "backendbrasil.com.br"}} (sem http) → {@code @URL}</li>
 *   <li>{@code {"url": "ftp://arquivos.com"}} ou {@code "javascript:alert(1)"} → {@code @URL} com o regexp,
 *       que só aceita http e https. Isso evita usar o encurtador para disfarçar link malicioso.</li>
 *   <li>URL com mais de 2048 caracteres → {@code @Size}, o mesmo limite da coluna url_original.</li>
 * </ul>
 */
public record EncurtarRequest(
        @NotBlank(message = "informe a url")
        @Size(max = 2048, message = "a url pode ter no máximo 2048 caracteres")
        // @URL é do Hibernate Validator: confere se o texto é uma URL bem formada.
        // O regexp restringe a http:// ou https:// seguido de pelo menos um caractere de host.
        @URL(regexp = "^(?i)https?://[^\\s/$.?#][^\\s]*$", message = "a url deve começar com http:// ou https://")
        String url) {
}
