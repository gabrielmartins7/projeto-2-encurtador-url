package io.github.gabrielmartins7.encurtador;

import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Ajudante dos testes para começar cada um com o Redis vazio.
 *
 * <p>Desde a etapa 8, o Redis guarda duas coisas: o cache ({@code link:*}) e os contadores do limite
 * ({@code limite:*}). Sem limpar os contadores, os POSTs de um teste somariam com os do anterior e, com o relógio
 * parado, logo daria 429 em teste que não tem nada a ver com limite.
 */
public final class RedisDeTeste {

    private RedisDeTeste() {
    }

    /**
     * {@code FLUSHDB}: apaga todas as chaves do banco Redis atual. NUNCA em produção (apaga tudo, de todo mundo);
     * no contêiner de teste, que é só nosso, é o jeito mais simples.
     *
     * <p>{@code execute(RedisCallback)} pega uma conexão, roda o comando e devolve a conexão ao pool, sem vazar.
     */
    public static void limpar(StringRedisTemplate redis) {
        redis.execute((RedisCallback<Void>) conexao -> {
            conexao.serverCommands().flushDb();
            return null;
        });
    }
}
