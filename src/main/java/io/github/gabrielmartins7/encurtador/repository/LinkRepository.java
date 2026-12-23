package io.github.gabrielmartins7.encurtador.repository;

import io.github.gabrielmartins7.encurtador.model.Link;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface LinkRepository extends JpaRepository<Link, Long> {

    // O Spring Data gera o SQL pelo nome do método: SELECT ... FROM link WHERE codigo = ?
    Optional<Link> findByCodigo(String codigo);

    boolean existsByCodigo(String codigo);
}
