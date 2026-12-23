package io.github.gabrielmartins7.encurtador.config;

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
 */
@Validated
@ConfigurationProperties("encurtador")
public record EncurtadorProperties(
        @DefaultValue("http://localhost:8080") @NotBlank String urlBase,
        @DefaultValue("30d") @NotNull Duration validade,
        @DefaultValue("7") @Min(5) @Max(10) int tamanhoCodigo,
        @DefaultValue("5") @Min(1) int tentativas) {
}
