package io.github.gabrielmartins7.encurtador.service;

import io.github.gabrielmartins7.encurtador.model.Link;

import java.time.Instant;

/**
 * O mínimo que o GET /{codigo} precisa saber de um link: para onde ir, até quando vale e o id (para contar o
 * acesso). É isto que vai para o cache, e não a entidade {@link Link} inteira.
 *
 * <p><b>Por que não guardar a entidade {@code Link} no Redis?</b>
 * <ul>
 *   <li>Ela tem dados que o redirecionamento não usa ({@code criadoEm}, {@code acessos}). O contador ainda ficaria
 *       desatualizado no cache a cada clique.</li>
 *   <li>Entidade JPA é presa ao Hibernate (proxies, estado gerenciado). Um record simples serializa sem surpresa.</li>
 *   <li>Quem lê do cache e quem lê do banco devolvem o MESMO tipo: o resto do código não sabe de onde veio.</li>
 * </ul>
 *
 * <p>Exemplo: {@code LinkResolvido[id=42, codigo=aZ3k9Qx, urlOriginal=https://backendbrasil.com.br,
 * expiraEm=2027-01-22T12:00:00Z]}
 *
 * @param id          id da linha no banco; usado no {@code UPDATE ... WHERE id = ?} do contador.
 * @param codigo      o código da URL curta, ex.: "aZ3k9Qx".
 * @param urlOriginal para onde redirecionar.
 * @param expiraEm    a partir de quando o link não vale mais.
 */
public record LinkResolvido(Long id, String codigo, String urlOriginal, Instant expiraEm) {

    /** Converte a entidade lida do banco. Ex.: {@code LinkResolvido.de(repositorio.findByCodigo("aZ3k9Qx").get())}. */
    public static LinkResolvido de(Link link) {
        return new LinkResolvido(link.getId(), link.getCodigo(), link.getUrlOriginal(), link.getExpiraEm());
    }

    /** Mesma regra da entidade: vence no instante exato do prazo ("agora não é antes de expiraEm"). */
    public boolean expirouEm(Instant agora) {
        return !agora.isBefore(expiraEm);
    }
}
