package io.github.gabrielmartins7.encurtador.controller;

import io.github.gabrielmartins7.encurtador.dto.EncurtarRequest;
import io.github.gabrielmartins7.encurtador.dto.EncurtarResponse;
import io.github.gabrielmartins7.encurtador.service.LinkService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Camada HTTP do encurtador: recebe a requisição, chama o service e monta a resposta.
 * Duas rotas: POST /shorten-url (cria o link) e GET /{codigo} (redireciona).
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

    /**
     * GET /{codigo}: manda o navegador para a URL original.
     *
     * <p>Exemplo (curl não segue redirecionamento sem {@code -L}, então dá para ver a resposta crua):
     * <pre>
     * curl -i localhost:8080/aZ3k9Qx
     *
     * HTTP/1.1 302
     * Location: https://backendbrasil.com.br
     * Cache-Control: no-store
     * </pre>
     * O navegador lê o {@code Location} e abre esse endereço sozinho. É isso que "redirecionar" quer dizer.
     *
     * <p><b>O padrão {@code {codigo:[A-Za-z0-9]{5,10}}}</b> diz ao Spring que esta rota só vale para 5 a 10 letras ou
     * números, a mesma regra do banco. Com isso:
     * <ul>
     *   <li>{@code /aZ3k9Qx} → entra aqui;</li>
     *   <li>{@code /ab}, {@code /abc-def}, {@code /favicon.ico} → nem entram: o Spring responde 404 sem ir ao banco;</li>
     *   <li>{@code /actuator/health} → não conflita, porque tem duas partes e aqui só cabe uma.</li>
     * </ul>
     *
     * <p><b>Por que 302 (Found) e não 301 (Moved Permanently)?</b> O navegador guarda o 301 para sempre: no segundo
     * clique ele nem pergunta ao servidor e vai direto para o destino. Aí o link nunca expiraria para aquela pessoa
     * e o contador não veria o clique. O 302 é "por enquanto está ali": o navegador pergunta toda vez.
     * O {@code Cache-Control: no-store} reforça isso para proxies e CDNs no meio do caminho.
     *
     * <p><b>Por que o header como texto, e não {@code URI.create(url)}?</b> A validação aceita URLs com caracteres
     * como a barra vertical ou as chaves, que o {@code java.net.URI} recusa com exceção. O navegador lida bem com eles,
     * então repassamos a URL exatamente como o usuário cadastrou.
     */
    @GetMapping("/{codigo:[A-Za-z0-9]{5,10}}")
    public ResponseEntity<Void> redirecionar(@PathVariable String codigo) {
        // Se o código não existir ou tiver vencido, o service lança LinkNaoEncontradoException → 404.
        var link = servico.resolver(codigo);

        return ResponseEntity.status(HttpStatus.FOUND)               // 302
                .header(HttpHeaders.LOCATION, link.urlOriginal())    // para onde ir
                .cacheControl(CacheControl.noStore())                // ninguém guarda esta resposta
                .build();                                            // sem corpo (ResponseEntity<Void>)
    }
}
