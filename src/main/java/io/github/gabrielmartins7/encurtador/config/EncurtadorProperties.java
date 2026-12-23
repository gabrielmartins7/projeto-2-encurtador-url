package io.github.gabrielmartins7.encurtador.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Configurações do encurtador, lidas das chaves que começam com "encurtador." no application.properties.
 *
 * <p>Exemplo no application.properties:
 * <pre>
 * encurtador.url-base=http://localhost:8080
 * encurtador.validade=30d
 * encurtador.tamanho-codigo=7
 * encurtador.tentativas=5
 * </pre>
 *
 * <p>Também dá para trocar por variável de ambiente, sem mexer no código (relaxed binding):
 * {@code ENCURTADOR_VALIDADE=1h}, {@code ENCURTADOR_URL_BASE=https://meu.dominio}.
 *
 * <p>{@code @Validated} faz o Spring conferir as anotações de validação NA SUBIDA. Exemplo:
 * com {@code encurtador.tamanho-codigo=3} a aplicação nem sobe e o log diz que o valor deve ser no mínimo 5.
 * Melhor quebrar na subida do que gerar códigos fora da regra em produção.
 *
 * @param urlBase       começo da URL curta devolvida ao cliente. Com "http://localhost:8080" e o código
 *                      "aZ3k9Qx", a resposta é "http://localhost:8080/aZ3k9Qx". Em produção seria o domínio
 *                      curto, por exemplo "https://enc.ur".
 * @param validade      por quanto tempo o link funciona depois de criado. Formatos aceitos: 30d, 12h, 90m, 45s.
 * @param tamanhoCodigo quantos caracteres tem o código. O desafio exige de 5 a 10.
 * @param tentativas    quantas vezes tentar um código novo quando o sorteado já existe (colisão).
 * @param cache         configurações do cache no Redis (grupo "encurtador.cache.*"), veja {@link Cache}.
 * @param limite        limite de requisições por IP (grupo "encurtador.limite.*"), veja {@link Limite}.
 * @param contagem      contagem de acessos em lote (grupo "encurtador.contagem.*"), veja {@link Contagem}.
 */
@Validated
@ConfigurationProperties("encurtador")
public record EncurtadorProperties(
        @DefaultValue("http://localhost:8080") @NotBlank String urlBase,
        @DefaultValue("30d") @NotNull Duration validade,
        @DefaultValue("7") @Min(5) @Max(10) int tamanhoCodigo,
        @DefaultValue("5") @Min(1) int tentativas,
        // @DefaultValue sem valor num record aninhado = "crie o Cache com os padrões dele" quando nada for
        // configurado. @Valid faz a validação descer para dentro do Cache.
        @DefaultValue @Valid Cache cache,
        @DefaultValue @Valid Limite limite,
        @DefaultValue @Valid Contagem contagem) {

    /**
     * Grupo aninhado: as chaves ficam {@code encurtador.cache.ttl} e {@code encurtador.cache.pausa-apos-falha}.
     * Por variável de ambiente: {@code ENCURTADOR_CACHE_ATIVO=false}, {@code ENCURTADOR_CACHE_TTL=10m}, {@code ENCURTADOR_CACHE_PAUSAAPOSFALHA=1m}.
     *
     * @param ativo           liga ou desliga o cache. Desligado ({@code ENCURTADOR_CACHE_ATIVO=false}), toda leitura vai ao
     *                        banco e nada é gravado no Redis. Serve para o teste de carga da etapa 10 comparar
     *                        "com cache" e "sem cache" com o mesmo código.
     * @param ttl             tempo máximo que um link fica no Redis (TTL = "time to live"). Depois disso o Redis
     *                        apaga a chave sozinho e a próxima leitura vai ao banco. Se o link vence antes, o TTL
     *                        é encurtado até o vencimento (veja {@code CacheDeLinks.guardar}).
     * @param pausaAposFalha  depois de uma falha do Redis, por quanto tempo nem tentar usá-lo e ir direto ao banco.
     *                        Evita que cada requisição perca tempo esperando um Redis que está fora do ar.
     */
    public record Cache(
            @DefaultValue("true") boolean ativo,
            @DefaultValue("1h") @NotNull Duration ttl,
            @DefaultValue("30s") @NotNull Duration pausaAposFalha) {
    }

    /**
     * Limite de requisições por IP (rate limit). Chaves: {@code encurtador.limite.ativo}, {@code .janela},
     * {@code .criar}, {@code .abrir} e {@code .pausa-apos-falha}. Ex. por variável de ambiente:
     * {@code ENCURTADOR_LIMITE_ATIVO=false} (desliga, útil no teste de carga da etapa 10).
     *
     * <p>Com os padrões: cada IP pode criar 10 links e abrir 120 links por minuto. A 11ª criação no mesmo minuto
     * recebe 429 Too Many Requests.
     *
     * @param ativo          liga ou desliga o limite inteiro.
     * @param janela         o tamanho da janela de contagem, ex.: 1m. O contador zera a cada janela.
     * @param criar          quantos POST /shorten-url um IP pode fazer por janela. Baixo: criar link custa
     *                       um INSERT e é o que um spammer faria em massa.
     * @param abrir          quantos GET /{codigo} um IP pode fazer por janela. Alto: é o uso normal (cliques), mas
     *                       ainda freia quem fica chutando códigos aleatórios.
     * @param pausaAposFalha depois de uma falha do Redis, por quanto tempo o limitador nem tenta (libera tudo).
     */
    public record Limite(
            @DefaultValue("true") boolean ativo,
            @DefaultValue("1m") @NotNull Duration janela,
            @DefaultValue("10") @Min(1) int criar,
            @DefaultValue("120") @Min(1) int abrir,
            @DefaultValue("30s") @NotNull Duration pausaAposFalha) {
    }

    /**
     * Contagem de acessos assíncrona (etapa 9). Chave: {@code encurtador.contagem.intervalo}.
     *
     * @param intervalo de quanto em quanto tempo os cliques acumulados em memória são gravados no banco, num lote só.
     *                  Menor = contador mais "fresco" no banco e menos cliques perdidos se a aplicação morrer de
     *                  repente. Maior = menos idas ao banco. 5s é um bom meio-termo.
     */
    public record Contagem(
            @DefaultValue("5s") @NotNull Duration intervalo) {
    }
}
