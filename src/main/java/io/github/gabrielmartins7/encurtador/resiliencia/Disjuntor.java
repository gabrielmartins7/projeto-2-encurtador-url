package io.github.gabrielmartins7.encurtador.resiliencia;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Um <b>circuit breaker</b> (disjuntor) bem simples, para proteger a aplicação de uma dependência fora do ar.
 *
 * <p>A ideia vem do disjuntor elétrico de casa: deu problema, ele "desarma" e corta a corrente por um tempo, em vez
 * de deixar o problema se repetir. Aqui, "corrente" são as chamadas ao Redis:
 * <pre>
 *   FECHADO (normal)      → as chamadas passam.
 *     │ uma chamada falhou
 *     ▼
 *   ABERTO (desarmado)    → durante a pausa (ex.: 30 s) ninguém chama o Redis; cada um segue sem ele.
 *     │ a pausa acabou
 *     ▼
 *   FECHADO de novo       → a próxima chamada tenta. Se falhar, abre outra vez.
 * </pre>
 * Atenção ao nome, que confunde no começo: disjuntor <b>aberto</b> = circuito interrompido = NÃO passa.
 *
 * <p><b>Por que isso importa?</b> Com o Redis fora, cada chamada esperaria o timeout (300 ms) para falhar. Com 1.000
 * requisições por segundo, seriam 1.000 esperas de 300 ms por segundo, todas inúteis. Com o disjuntor, só a
 * primeira espera; as outras já sabem que o Redis está fora.
 *
 * <p>Não é um bean do Spring: cada componente que usa o Redis cria o seu ({@code new Disjuntor("cache", ...)}).
 * Assim uma falha no limitador não pausa o cache e vice-versa, e os logs dizem quem falhou. Em produção usaríamos o
 * Resilience4j, que tem um estado intermediário ("meio aberto", que deixa passar só algumas chamadas de teste),
 * contagem de falhas por janela e métricas prontas.
 */
public class Disjuntor {

    private static final Logger log = LoggerFactory.getLogger(Disjuntor.class);

    private final String nome;
    private final Duration pausa;
    private final Clock relogio;

    /**
     * Até quando o disjuntor fica aberto. {@code Instant.MIN} = "nunca abriu".
     *
     * <p>{@code volatile}: várias threads (requisições) leem e escrevem este campo ao mesmo tempo. Sem ele, uma
     * thread poderia seguir vendo o valor antigo, guardado no cache do processador. Não precisa de lock: se duas
     * threads abrirem o disjuntor juntas, o resultado é o mesmo.
     */
    private volatile Instant abertoAte = Instant.MIN;

    /**
     * @param nome    aparece no log, ex.: "cache" ou "limite".
     * @param pausa   quanto tempo fica aberto depois de uma falha, ex.: {@code Duration.ofSeconds(30)}.
     * @param relogio de onde vem o "agora" (nos testes, um relógio que o teste controla).
     */
    public Disjuntor(String nome, Duration pausa, Clock relogio) {
        this.nome = nome;
        this.pausa = pausa;
        this.relogio = relogio;
    }

    /** {@code true} = está desarmado, não chame o Redis agora. */
    public boolean aberto() {
        return Instant.now(relogio).isBefore(abertoAte);
    }

    /**
     * Abre o disjuntor por {@code pausa} e registra o motivo no log. O log sai só com a mensagem da causa, sem a
     * pilha inteira: com o Redis fora seriam milhares de pilhas iguais, enterrando o resto do log.
     *
     * @param operacao o que se tentava fazer, ex.: "ler o codigo aZ3k9Qx".
     * @param falha    a exceção que aconteceu.
     */
    public void registrarFalha(String operacao, Exception falha) {
        abertoAte = Instant.now(relogio).plus(pausa);
        Throwable causa = falha;
        while (causa.getCause() != null) { // desce até a causa raiz, ex.: "Connection refused"
            causa = causa.getCause();
        }
        log.warn("Redis indisponivel [{}] ao {} ({}). Disjuntor aberto ate {}.",
                nome, operacao, causa.getMessage(), abertoAte);
    }
}
