package io.github.gabrielmartins7.encurtador.service;

import io.github.gabrielmartins7.encurtador.cache.CacheDeLinks;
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
    private final CacheDeLinks cache;

    // Injeção pelo construtor: o Spring vê os 5 parâmetros e entrega os beans correspondentes.
    public LinkService(LinkRepository repositorio, GeradorDeCodigo gerador,
                       EncurtadorProperties propriedades, Clock relogio, CacheDeLinks cache) {
        this.repositorio = repositorio;
        this.gerador = gerador;
        this.propriedades = propriedades;
        this.relogio = relogio;
        this.cache = cache;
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
     * <p>Os caminhos possíveis, com "agora" = 23/12/2026 12:00:
     * <pre>
     *   resolver("aZ3k9Qx")  está no Redis, vence em 22/01   → 302, sem SELECT no banco      (acerto de cache)
     *   resolver("bW4m2Ty")  não está no Redis, está no banco → SELECT, guarda no Redis, 302  (falta de cache)
     *   resolver("Velho01")  venceu em 20/12/2026            → LinkNaoEncontradoException.expirado    (404)
     *   resolver("naoTem1")  não existe no banco             → LinkNaoEncontradoException.inexistente (404)
     * </pre>
     *
     * <p><b>Ordem das checagens:</b> primeiro "existe?" (cache, depois banco), depois "venceu?" e só então soma o
     * acesso. A checagem de vencimento roda SEMPRE, mesmo para o que veio do cache: o TTL do Redis já some com a
     * chave no vencimento, mas não confiamos só nele (relógios de máquinas diferentes podem divergir uns segundos).
     *
     * <p><b>Sem {@code @Transactional}:</b> são comandos independentes (um SELECT e um UPDATE). O
     * {@code somarAcesso} já abre a própria transação. Uma transação em volta só seguraria a conexão por mais tempo.
     *
     * <p><b>O que o cache ainda NÃO resolve:</b> o UPDATE do contador continua indo ao banco em todo clique. Na etapa 9
     * a contagem sai do caminho da requisição (assíncrona), e aí o redirecionamento com acerto de cache não toca no
     * banco nenhuma vez.
     *
     * @return o link válido; o controller usa {@code urlOriginal()} no header Location.
     * @throws LinkNaoEncontradoException se o código não existe ou o link já venceu.
     */
    public LinkResolvido resolver(String codigo) {
        // orElseGet: se o cache devolveu vazio, executa a lambda (banco). Se achou, a lambda nem roda.
        // Diferente do orElse(...), que calcularia o argumento SEMPRE, indo ao banco mesmo com acerto de cache.
        LinkResolvido link = cache.buscar(codigo).orElseGet(() -> buscarNoBanco(codigo));

        if (link.expirouEm(Instant.now(relogio))) {
            throw LinkNaoEncontradoException.expirado(codigo, link.expiraEm());
        }

        // UPDATE link SET acessos = acessos + 1 WHERE id = ?  (atômico, veja o comentário no LinkRepository).
        // Devolve quantas linhas mudaram. 0 = o link estava no cache mas não está mais no banco (foi apagado).
        // Aí o cache está velho: tiramos a chave e respondemos 404, como se nunca tivesse existido.
        if (repositorio.somarAcesso(link.id()) == 0) {
            cache.remover(codigo);
            throw LinkNaoEncontradoException.inexistente(codigo);
        }
        return link;
    }

    /**
     * Falta de cache: lê do banco e já guarda no Redis para o próximo acesso.
     * O {@code guardar} não guarda link vencido, então um link velho não ocupa espaço no Redis.
     *
     * <p><b>Não guardamos o "não existe"</b> (o chamado cache negativo). Quem chutar códigos aleatórios vai sempre ao
     * banco. Isso é aceitável porque o SELECT pelo índice único é rápido e porque a etapa 8 (limite de requisições
     * por IP) freia quem fica chutando.
     */
    private LinkResolvido buscarNoBanco(String codigo) {
        LinkResolvido link = repositorio.findByCodigo(codigo)
                .map(LinkResolvido::de) // Optional<Link> → Optional<LinkResolvido>
                .orElseThrow(() -> LinkNaoEncontradoException.inexistente(codigo));
        cache.guardar(link);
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
