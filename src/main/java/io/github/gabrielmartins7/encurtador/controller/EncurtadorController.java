package io.github.gabrielmartins7.encurtador.controller;

import io.github.gabrielmartins7.encurtador.dto.EncurtarRequest;
import io.github.gabrielmartins7.encurtador.dto.EncurtarResponse;
import io.github.gabrielmartins7.encurtador.service.LinkService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Camada HTTP do encurtador: recebe JSON, chama o service e devolve JSON.
 *
 * <p>Exemplo com curl (no PowerShell use curl.exe):
 * <pre>
 * curl -X POST localhost:8080/shorten-url -H "Content-Type: application/json" \
 *      -d '{"url": "https://backendbrasil.com.br"}'
 *
 * HTTP/1.1 200
 * {"url":"http://localhost:8080/aZ3k9Qx","expiraEm":"2027-01-22T12:00:00Z"}
 * </pre>
 */
@RestController
public class EncurtadorController {

    private final LinkService servico;

    public EncurtadorController(LinkService servico) {
        this.servico = servico;
    }

    /**
     * POST /shorten-url.
     *
     * <ul>
     *   <li>{@code @RequestBody}: converte o JSON do corpo no record {@link EncurtarRequest} (Jackson).</li>
     *   <li>{@code @Valid}: roda as validações do record ANTES de entrar no método. Se falhar, o método nem
     *       executa: o Spring lança MethodArgumentNotValidException e o {@code TratadorDeErros} responde 400.</li>
     * </ul>
     *
     * <p>Devolve 200 (e não 201) porque é o que o enunciado do desafio mostra.
     */
    @PostMapping("/shorten-url")
    public EncurtarResponse encurtar(@Valid @RequestBody EncurtarRequest pedido) {
        var link = servico.encurtar(pedido.url());
        return new EncurtarResponse(servico.urlCurta(link), link.getExpiraEm());
    }
}
