package io.github.gabrielmartins7.encurtador.repository;

import io.github.gabrielmartins7.encurtador.model.Link;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Acesso à tabela {@code link}. É só uma interface: o Spring Data cria a implementação sozinho quando a
 * aplicação sobe.
 *
 * <p>Ao estender {@code JpaRepository<Link, Long>} (entidade Link, chave do tipo Long) já ganhamos de graça:
 * {@code save}, {@code saveAndFlush}, {@code findById}, {@code findAll}, {@code count}, {@code deleteAll}...
 */
public interface LinkRepository extends JpaRepository<Link, Long> {

    /**
     * O Spring Data monta o SQL lendo o NOME do método: find + By + Codigo →
     * {@code SELECT * FROM link WHERE codigo = ?}.
     *
     * <p>Devolve {@code Optional} porque o código pode não existir. Ex.:
     * {@code findByCodigo("aZ3k9Qx")} → {@code Optional[Link]}; {@code findByCodigo("naoTem")} → {@code Optional.empty}.
     * O Optional obriga quem chama a tratar o "não achou", em vez de tomar um NullPointerException.
     */
    Optional<Link> findByCodigo(String codigo);

    /**
     * exists + By + Codigo → {@code SELECT 1 FROM link WHERE codigo = ? LIMIT 1}. Mais leve que trazer a linha
     * inteira só para saber se ela existe. Usado na 1ª barreira contra colisão do {@code LinkService.encurtar}.
     */
    boolean existsByCodigo(String codigo);

    /**
     * Soma 1 no contador de acessos <b>direto no banco</b>, numa instrução só:
     * {@code UPDATE link SET acessos = acessos + 1 WHERE id = ?}.
     *
     * <p><b>Por que não fazer {@code link.setAcessos(link.getAcessos() + 1)} e salvar?</b> Porque perde cliques
     * quando duas pessoas abrem o link ao mesmo tempo (o chamado "lost update"):
     * <pre>
     *   requisição A lê acessos = 10        requisição B lê acessos = 10
     *   A calcula 10 + 1 e grava 11         B calcula 10 + 1 e grava 11   → deveria ser 12!
     * </pre>
     * Com {@code acessos = acessos + 1} quem soma é o PostgreSQL, que trava a linha durante o UPDATE: o B espera
     * o A terminar e soma em cima do 11. O teste {@code acessosSimultaneosNaoSePerdem} prova isso com 50 threads.
     *
     * <ul>
     *   <li>{@code @Query}: escrevemos o comando em JPQL (parecido com SQL, mas usa os nomes da classe Java:
     *       {@code Link l}, {@code l.acessos}).</li>
     *   <li>{@code @Modifying}: avisa que é UPDATE/DELETE, não SELECT. Sem isso o Spring tenta ler um resultado
     *       e dá erro.</li>
     *   <li>{@code @Transactional}: todo comando que escreve precisa de uma transação. Se quem chama já tiver
     *       uma, este método entra nela; senão, abre uma só para ele.</li>
     * </ul>
     *
     * @return quantas linhas foram alteradas: 1 se o id existe, 0 se não.
     */
    @Transactional
    @Modifying
    @Query("UPDATE Link l SET l.acessos = l.acessos + 1 WHERE l.id = :id")
    int somarAcesso(@Param("id") Long id);
}
