package io.github.gabrielmartins7.encurtador.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Um link encurtado: uma linha da tabela {@code link}.
 *
 * <p><b>Quem cria a tabela?</b> A migração {@code V1__cria_tabela_link.sql} do Flyway. O Hibernate NÃO cria nem
 * altera nada: com {@code spring.jpa.hibernate.ddl-auto=validate} ele só confere, ao subir, se cada campo desta
 * classe tem uma coluna com o mesmo nome e tipo. Se você renomear um campo aqui e esquecer da migração, a
 * aplicação nem sobe (erro "Schema-validation: missing column").
 *
 * <p>Exemplo de linha:
 * <pre>
 *  id | codigo  | url_original                 | criado_em            | expira_em            | acessos
 * ----+---------+------------------------------+----------------------+----------------------+--------
 *   1 | aZ3k9Qx | https://backendbrasil.com.br | 2026-12-23 12:00:00Z | 2027-01-22 12:00:00Z |      42
 * </pre>
 *
 * <p><b>Por que não tem setters?</b> Ninguém deve mudar o código ou a URL de um link depois de criado. Sem setter,
 * isso é impossível pelo código Java. O contador de acessos também não tem setter: ele é somado direto no banco
 * por {@code LinkRepository.somarAcesso}, para não perder cliques quando muita gente abre o link ao mesmo tempo.
 */
@Entity                 // "esta classe é uma tabela" para o JPA
@Table(name = "link")   // nome da tabela; sem isto o JPA usaria o nome da classe
public class Link {

    /**
     * Chave primária. {@code IDENTITY} = o próprio PostgreSQL gera o número (coluna
     * {@code GENERATED ALWAYS AS IDENTITY}): 1, 2, 3... O Java só descobre o valor depois do INSERT.
     * É {@code Long} (objeto) e não {@code long} porque fica {@code null} até o link ser salvo.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** O pedaço da URL curta: em "http://localhost:8080/aZ3k9Qx" o código é "aZ3k9Qx". Único na tabela. */
    @Column(nullable = false, unique = true, length = 10)
    private String codigo;

    /** Para onde o link leva. Ex.: "https://backendbrasil.com.br/vagas?cidade=sp". Até 2048 caracteres. */
    @Column(name = "url_original", nullable = false, length = 2048)
    private String urlOriginal;

    /**
     * Quando foi criado. {@code Instant} é um ponto exato na linha do tempo, sempre em UTC, sem fuso: casa com o
     * {@code TIMESTAMPTZ} do PostgreSQL. {@code updatable = false}: o Hibernate nunca põe esta coluna num UPDATE.
     */
    @Column(name = "criado_em", nullable = false, updatable = false)
    private Instant criadoEm;

    /** A partir deste instante o link não redireciona mais. Ex.: criado em 23/12 com validade 30d → 22/01. */
    @Column(name = "expira_em", nullable = false)
    private Instant expiraEm;

    /** Quantas vezes o link foi aberto (GET /{codigo} que redirecionou). Começa em 0 (DEFAULT 0 no banco). */
    @Column(nullable = false)
    private long acessos;

    /**
     * Exigido pelo JPA: ao ler uma linha do banco, o Hibernate cria o objeto vazio com este construtor e depois
     * preenche os campos. {@code protected} para o resto do código não usar por engano.
     */
    protected Link() {
    }

    /**
     * O construtor que o nosso código usa. Ex.:
     * {@code new Link("aZ3k9Qx", "https://backendbrasil.com.br", agora, agora.plus(Duration.ofDays(30)))}
     */
    public Link(String codigo, String urlOriginal, Instant criadoEm, Instant expiraEm) {
        this.codigo = codigo;
        this.urlOriginal = urlOriginal;
        this.criadoEm = criadoEm;
        this.expiraEm = expiraEm;
    }

    /**
     * O link já venceu no instante {@code agora}? A regra fica aqui, na entidade, e não espalhada pelo código.
     *
     * <p>"Não é antes do prazo" = "é igual ou depois". Com expiraEm = 22/01 12:00:00:
     * <ul>
     *   <li>22/01 11:59:59 → {@code false}, ainda vale;</li>
     *   <li>22/01 12:00:00 → {@code true}, venceu exatamente no prazo;</li>
     *   <li>23/01 → {@code true}.</li>
     * </ul>
     * Recebe o {@code agora} como parâmetro (em vez de chamar {@code Instant.now()}) para o teste controlar o tempo.
     */
    public boolean expirouEm(Instant agora) {
        return !agora.isBefore(expiraEm);
    }

    // Só getters: leitura liberada, escrita não (veja o comentário da classe).

    public Long getId() {
        return id;
    }

    public String getCodigo() {
        return codigo;
    }

    public String getUrlOriginal() {
        return urlOriginal;
    }

    public Instant getCriadoEm() {
        return criadoEm;
    }

    public Instant getExpiraEm() {
        return expiraEm;
    }

    public long getAcessos() {
        return acessos;
    }
}
