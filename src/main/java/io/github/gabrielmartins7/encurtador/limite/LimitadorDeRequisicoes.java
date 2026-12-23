package io.github.gabrielmartins7.encurtador.limite;

import io.github.gabrielmartins7.encurtador.config.EncurtadorProperties;
import io.github.gabrielmartins7.encurtador.resiliencia.Disjuntor;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Conta as requisições de cada IP no Redis e diz se a próxima pode passar (rate limiting).
 *
 * <h2>O algoritmo: janela fixa (fixed window)</h2>
 * O tempo é cortado em janelas do mesmo tamanho (1 minuto: 12:00:00–12:00:59, 12:01:00–12:01:59...). Cada IP tem um
 * contador por janela. Cada requisição soma 1; passou do limite, 429. Na janela seguinte a chave é outra, então o
 * contador "zera" sozinho.
 * <pre>
 *   Redis, limite criar = 10/min, IP 203.0.113.7 às 12:00:20:
 *   GET limite:criar:203.0.113.7:1798027200  →  "3"     (1798027200 = 12:00:00 em segundos desde 1970)
 *   TTL limite:criar:203.0.113.7:1798027200  →  40      (o Redis apaga a chave quando a janela acaba)
 * </pre>
 *
 * <p><b>Outros algoritmos</b> (para saber que existem e o que cada um resolve):
 * <ul>
 *   <li><b>Janela fixa</b> (este): simples, 1 chave por IP. Ponto fraco: na virada é possível fazer o dobro. 10 às
 *       12:00:59 e mais 10 às 12:01:00 = 20 em 2 segundos. Para um encurtador, aceitável.</li>
 *   <li><b>Janela deslizante</b>: conta as requisições dos últimos 60 s a partir de agora, sem virada. Mais justa,
 *       mas guarda mais dados (um registro por requisição) ou faz uma aproximação ponderada.</li>
 *   <li><b>Token bucket</b> (balde de fichas): o balde enche N fichas por segundo até um máximo; cada requisição
 *       gasta uma. Permite rajadas curtas e controla a média. É o que AWS API Gateway e Stripe usam.</li>
 * </ul>
 *
 * <h2>Por que um script Lua?</h2>
 * Precisamos de dois comandos: {@code INCR} (soma 1 e devolve o novo valor) e, só na primeira vez, {@code PEXPIRE}
 * (põe o prazo de validade). Dois comandos separados têm dois problemas:
 * <ul>
 *   <li>se a aplicação cair entre os dois, a chave fica sem prazo e o IP fica bloqueado para sempre;</li>
 *   <li>são duas idas e voltas pela rede em vez de uma.</li>
 * </ul>
 * O Redis roda um script Lua inteiro sem intercalar comandos de outros clientes: o script é <b>atômico</b>. Igual ao
 * {@code UPDATE ... acessos = acessos + 1} do PostgreSQL: quem soma é o servidor, sem condição de corrida.
 *
 * <h2>E se o Redis cair? Liberar ou bloquear?</h2>
 * Aqui escolhemos <b>liberar</b> (em inglês, "fail open"): sem Redis, ninguém é limitado. O limite protege contra
 * abuso, mas bloquear todo mundo porque o contador caiu seria derrubar a API inteira por causa de uma proteção. Em
 * outros lugares a escolha é a oposta ("fail closed"): num login, sem contador de tentativas, é mais seguro recusar
 * do que deixar alguém testar senhas à vontade. A pergunta certa é: o que é pior aqui, abuso ou indisponibilidade?
 */
@Component
public class LimitadorDeRequisicoes {

    /**
     * O script, em Lua. KEYS[1] = a chave do contador; ARGV[1] = o prazo em milissegundos.
     * <pre>
     *   local atual = redis.call('INCR', KEYS[1])          -- soma 1; se a chave não existia, ela nasce com 1
     *   if atual == 1 then                                 -- primeira requisição desta janela?
     *     redis.call('PEXPIRE', KEYS[1], ARGV[1])          --   então põe o prazo (só uma vez)
     *   end
     *   return atual                                       -- devolve quantas já foram, contando esta
     * </pre>
     * {@code RedisScript.of} guarda o script e o tipo de retorno. O Spring manda o script pelo hash (EVALSHA), então
     * o texto só trafega na primeira vez.
     */
    private static final RedisScript<Long> SOMAR_NA_JANELA = RedisScript.of("""
            local atual = redis.call('INCR', KEYS[1])
            if atual == 1 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return atual
            """, Long.class);

    private final StringRedisTemplate redis;
    private final EncurtadorProperties.Limite configuracao;
    private final Clock relogio;
    private final MeterRegistry metricas;
    private final Disjuntor disjuntor;

    public LimitadorDeRequisicoes(StringRedisTemplate redis, EncurtadorProperties propriedades, Clock relogio,
                                  MeterRegistry metricas) {
        this.redis = redis;
        this.configuracao = propriedades.limite();
        this.relogio = relogio;
        this.metricas = metricas;
        this.disjuntor = new Disjuntor("limite", configuracao.pausaAposFalha(), relogio);
    }

    /**
     * Gasta uma requisição do {@code ip} no {@code grupo}. Ex.: {@code consumir("criar", "203.0.113.7", 10)}.
     *
     * <p>Cálculo da janela, com janela de 60 s e agora = 12:00:20 (1798027220 segundos):
     * <pre>
     *   inicio = 1798027220 − (1798027220 % 60) = 1798027200   (12:00:00)
     *   fim    = inicio + 60                    = 1798027260   (12:01:00)
     *   faltam = fim − agora                    = 40 segundos
     * </pre>
     *
     * @param grupo  separa contadores por tipo de rota ("criar" e "abrir"): gastar um não gasta o outro.
     * @param ip     o endereço de quem chamou.
     * @param limite quantas cabem por janela neste grupo.
     */
    public Consumo consumir(String grupo, String ip, int limite) {
        if (disjuntor.aberto()) {
            contar(grupo, "sem-redis");
            return Consumo.liberadoSemContagem(limite);
        }

        long tamanho = configuracao.janela().toSeconds();
        long agora = relogio.instant().getEpochSecond();
        long inicio = agora - (agora % tamanho);
        long faltam = inicio + tamanho - agora;
        String chave = "limite:" + grupo + ":" + ip + ":" + inicio;

        try {
            // execute(script, chaves, argumentos...) → EVALSHA <hash> 1 limite:criar:203.0.113.7:1798027200 40000
            Long usadas = redis.execute(SOMAR_NA_JANELA, List.of(chave),
                    String.valueOf(Duration.ofSeconds(faltam).toMillis()));
            long contagem = usadas == null ? 1 : usadas;

            boolean permitido = contagem <= limite;
            contar(grupo, permitido ? "permitido" : "bloqueado");
            int restantes = (int) Math.max(0, limite - contagem);
            return new Consumo(permitido, limite, restantes, faltam);
        } catch (DataAccessException falha) {
            disjuntor.registrarFalha("contar " + chave, falha);
            contar(grupo, "sem-redis");
            return Consumo.liberadoSemContagem(limite);
        }
    }

    /**
     * Métrica {@code encurtador.limite} com as tags grupo e resultado. Ex.:
     * {@code GET /actuator/metrics/encurtador.limite?tag=grupo:criar&tag=resultado:bloqueado}.
     * {@code metricas.counter(nome, tags...)} cria o contador na primeira vez e devolve o mesmo nas próximas.
     */
    private void contar(String grupo, String resultado) {
        metricas.counter("encurtador.limite", "grupo", grupo, "resultado", resultado).increment();
    }
}
