package io.github.gabrielmartins7.encurtador.service;

import io.github.gabrielmartins7.encurtador.config.EncurtadorProperties;
import io.github.gabrielmartins7.encurtador.model.Link;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;

/**
 * Regras de negÃ³cio dos links. O controller sÃ³ traduz HTTP; quem decide Ã© esta classe.
 *
 * <p>Fluxo do {@link #encurtar(String)} com a URL "https://backendbrasil.com.br":
 * <ol>
 *   <li>sorteia um cÃ³digo, por exemplo "aZ3k9Qx";</li>
 *   <li>se ele jÃ¡ existe no banco, sorteia outro (atÃ© {@code encurtador.tentativas} vezes);</li>
 *   <li>grava: {@code INSERT INTO link (codigo, url_original, criado_em, expira_em, acessos)
 *       VALUES ('aZ3k9Qx', 'https://backendbrasil.com.br', '2026-12-23 12:00Z', '2027-01-22 12:00Z', 0)};</li>
 *   <li>devolve o link salvo; o controller monta "http://localhost:8080/aZ3k9Qx".</li>
 * </ol>
 */
@Service
public class LinkService {

    private static final Logger log = LoggerFactory.getLogger(LinkService.class);

    private final LinkRepository repositorio;
    private final GeradorDeCodigo gerador;
    private final EncurtadorProperties propriedades;
    private final Clock relogio;

    // InjeÃ§Ã£o pelo construtor: o Spring vÃª os 4 parÃ¢metros e entrega os beans correspondentes.
    public LinkService(LinkRepository repositorio, GeradorDeCodigo gerador,
                       EncurtadorProperties propriedades, Clock relogio) {
        this.repositorio = repositorio;
        this.gerador = gerador;
        this.propriedades = propriedades;
        this.relogio = relogio;
    }

    /**
     * Cria um link curto para {@code urlOriginal}.
     *
     * <p><b>Por que este mÃ©todo NÃƒO tem {@code @Transactional}?</b> Cada {@code saveAndFlush} roda na sua
     * prÃ³pria transaÃ§Ã£o (o {@code JpaRepository} jÃ¡ faz isso). Se o INSERT bater no Ã­ndice Ãºnico, sÃ³ aquela
     * transaÃ§Ã£o Ã© desfeita e o laÃ§o tenta de novo. Dentro de uma transaÃ§Ã£o Ãºnica, o primeiro erro marcaria a
     * transaÃ§Ã£o inteira como "sÃ³ pode desfazer" e a nova tentativa falharia tambÃ©m.
     *
     * @return o link jÃ¡ gravado, com id, cÃ³digo e data de expiraÃ§Ã£o.
     * @throws CodigoIndisponivelException se todas as tentativas colidirem.
     */
    public Link encurtar(String urlOriginal) {
        Instant agora = Instant.now(relogio);
        Instant expiraEm = agora.plus(propriedades.validade()); // ex.: 23/12 12:00 + 30d = 22/01 12:00

        for (int tentativa = 1; tentativa <= propriedades.tentativas(); tentativa++) {
            String codigo = gerador.gerar(propriedades.tamanhoCodigo());

            // 1Âª barreira: pergunta ao banco antes (SELECT ... WHERE codigo = ?). Resolve quase todos os casos.
            if (repositorio.existsByCodigo(codigo)) {
                log.warn("Colisao do codigo {} na tentativa {}", codigo, tentativa);
                continue;
            }

            try {
                // saveAndFlush = INSERT imediato. Sem o "flush", o erro do Ã­ndice Ãºnico sÃ³ apareceria no fim
                // da transaÃ§Ã£o, fora deste try.
                Link salvo = repositorio.saveAndFlush(new Link(codigo, urlOriginal, agora, expiraEm));
                log.info("Link criado: codigo={}, expiraEm={}", codigo, expiraEm);
                return salvo;
            } catch (DataIntegrityViolationException corrida) {
                // 2Âª barreira: entre o exists e o INSERT, outra requisiÃ§Ã£o pode ter gravado o MESMO cÃ³digo
                // (condiÃ§Ã£o de corrida). O Ã­ndice Ãºnico uk_link_codigo recusa o segundo INSERT e caÃ­mos aqui.
                log.warn("Codigo {} gravado por outra requisicao ao mesmo tempo, tentando outro", codigo);
            }
        }
        throw new CodigoIndisponivelException(propriedades.tentativas());
    }

    /**
     * Monta a URL curta que o cliente vai compartilhar.
     * Ex.: url-base "http://localhost:8080" + cÃ³digo "aZ3k9Qx" â†’ "http://localhost:8080/aZ3k9Qx".
     */
    public String urlCurta(Link link) {
        return propriedades.urlBase() + "/" + link.getCodigo();
    }
}
