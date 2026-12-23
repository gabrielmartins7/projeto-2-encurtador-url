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
 * Regras de negócio dos links. O controller só traduz HTTP; quem decide é esta classe.
 * Dois casos de uso: {@link #encurtar(String)} (POST /shorten-url) e {@link #resolver(String)} (GET /{codigo}).
 *
 * <p>Fluxo do {@link #encurtar(String)} com a URL "https://backendbrasil.com.br":
 * <ol>
 *   <li>sorteia um código, por exemplo "aZ3k9Qx";</li>
 *   <li>se ele já existe no banco, sorteia outro (até {@code encurtador.tentativas} vezes);</li>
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

    // Injeção pelo construtor: o Spring vê os 4 parâmetros e entrega os beans correspondentes.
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
     * <p><b>Por que este método NÃO tem {@code @Transactional}?</b> Cada {@code saveAndFlush} roda na sua
     * própria transação (o {@code JpaRepository} já faz isso). Se o INSERT bater no índice único, só aquela
     * transação é desfeita e o laço tenta de novo. Dentro de uma transação única, o primeiro erro marcaria a
     * transação inteira como "só pode desfazer" e a nova tentativa falharia também.
     *
     * @return o link já gravado, com id, código e data de expiração.
     * @throws CodigoIndisponivelException se todas as tentativas colidirem.
     */
    public Link encurtar(String urlOriginal) {
        Instant agora = Instant.now(relogio);
        Instant expiraEm = agora.plus(propriedades.validade()); // ex.: 23/12 12:00 + 30d = 22/01 12:00

        for (int tentativa = 1; tentativa <= propriedades.tentativas(); tentativa++) {
            String codigo = gerador.gerar(propriedades.tamanhoCodigo());

            // 1ª barreira: pergunta ao banco antes (SELECT ... WHERE codigo = ?). Resolve quase todos os casos.
            if (repositorio.existsByCodigo(codigo)) {
                log.warn("Colisao do codigo {} na tentativa {}", codigo, tentativa);
                continue;
            }

            try {
                // saveAndFlush = INSERT imediato. Sem o "flush", o erro do índice único só apareceria no fim
                // da transação, fora deste try.
                Link salvo = repositorio.saveAndFlush(new Link(codigo, urlOriginal, agora, expiraEm));
                log.info("Link criado: codigo={}, expiraEm={}", codigo, expiraEm);
                return salvo;
            } catch (DataIntegrityViolationException corrida) {
                // 2ª barreira: entre o exists e o INSERT, outra requisição pode ter gravado o MESMO código
                // (condição de corrida). O índice único uk_link_codigo recusa o segundo INSERT e caímos aqui.
                log.warn("Codigo {} gravado por outra requisicao ao mesmo tempo, tentando outro", codigo);
            }
        }
        throw new CodigoIndisponivelException(propriedades.tentativas());
    }

    /**
     * Descobre para onde o código leva e conta o acesso. É o coração do GET /{codigo}.
     *
     * <p>Os três caminhos possíveis, com "agora" = 23/12/2026 12:00:
     * <pre>
     *   resolver("aZ3k9Qx")  link vence em 22/01/2027  → devolve o link, acessos 41 → 42  (o controller responde 302)
     *   resolver("Velho01")  link venceu em 20/12/2026 → LinkNaoEncontradoException.expirado    (404)
     *   resolver("naoTem1")  não existe no banco      → LinkNaoEncontradoException.inexistente (404)
     * </pre>
     *
     * <p><b>Ordem das checagens:</b> primeiro "existe?", depois "venceu?" e só então soma o acesso. Link expirado
     * não conta clique: o contador mede redirecionamentos que funcionaram.
     *
     * <p><b>Sem {@code @Transactional} aqui também:</b> são dois comandos independentes (um SELECT e um UPDATE).
     * O {@code somarAcesso} já abre a própria transação. Uma transação em volta dos dois só seguraria a conexão
     * com o banco por mais tempo, sem proteger nada a mais.
     *
     * <p>Na etapa 7 o SELECT passa a ser lido do Redis (cache), e na etapa 9 a contagem sai do caminho da
     * requisição (assíncrona), para o redirecionamento ficar ainda mais rápido.
     *
     * @return o link válido; o controller usa {@code getUrlOriginal()} no header Location.
     * @throws LinkNaoEncontradoException se o código não existe ou o link já venceu.
     */
    public Link resolver(String codigo) {
        // orElseThrow: se o Optional estiver vazio, lança a exceção que a lambda cria; se não, devolve o Link.
        Link link = repositorio.findByCodigo(codigo)
                .orElseThrow(() -> LinkNaoEncontradoException.inexistente(codigo));

        if (link.expirouEm(Instant.now(relogio))) {
            throw LinkNaoEncontradoException.expirado(codigo, link.getExpiraEm());
        }

        // UPDATE link SET acessos = acessos + 1 WHERE id = ?  (atômico, veja o comentário no LinkRepository)
        repositorio.somarAcesso(link.getId());
        return link;
    }

    /**
     * Monta a URL curta que o cliente vai compartilhar.
     * Ex.: url-base "http://localhost:8080" + código "aZ3k9Qx" → "http://localhost:8080/aZ3k9Qx".
     */
    public String urlCurta(Link link) {
        return propriedades.urlBase() + "/" + link.getCodigo();
    }
}
