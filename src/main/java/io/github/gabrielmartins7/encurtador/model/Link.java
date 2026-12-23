package io.github.gabrielmartins7.encurtador.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Um link encurtado. A tabela é criada pela migração V1 do Flyway; o Hibernate só confere
 * se esta classe bate com ela (spring.jpa.hibernate.ddl-auto=validate).
 */
@Entity
@Table(name = "link")
public class Link {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 10)
    private String codigo;

    @Column(name = "url_original", nullable = false, length = 2048)
    private String urlOriginal;

    @Column(name = "criado_em", nullable = false, updatable = false)
    private Instant criadoEm;

    @Column(name = "expira_em", nullable = false)
    private Instant expiraEm;

    @Column(nullable = false)
    private long acessos;

    /** Exigido pelo JPA, que cria o objeto antes de preencher os campos. Não use no código. */
    protected Link() {
    }

    public Link(String codigo, String urlOriginal, Instant criadoEm, Instant expiraEm) {
        this.codigo = codigo;
        this.urlOriginal = urlOriginal;
        this.criadoEm = criadoEm;
        this.expiraEm = expiraEm;
    }

    public boolean expirouEm(Instant agora) {
        return !agora.isBefore(expiraEm);
    }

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
