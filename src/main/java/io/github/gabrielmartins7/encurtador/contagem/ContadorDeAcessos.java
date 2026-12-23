package io.github.gabrielmartins7.encurtador.contagem;

import io.github.gabrielmartins7.encurtador.cache.CacheDeLinks;
import io.github.gabrielmartins7.encurtador.service.LinkResolvido;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Conta os cliques <b>fora do caminho da requisição</b>: o GET /{codigo} só anota o clique na memória e responde o
 * 302 na hora. De tempos em tempos (padrão: 5 s) um agendador grava tudo que acumulou no banco, num lote só.
 *
 * <pre>
 *   ANTES (etapa 5): cada clique         → UPDATE link SET acessos = acessos + 1 WHERE id = 42   (1 ida ao banco)
 *   AGORA:           cada clique         → pendentes[42] += 1                                    (memória, ~nanossegundos)
 *                    a cada 5 segundos   → UPDATE link SET acessos = acessos + 37 WHERE id = 42  ┐ um lote,
 *                                          UPDATE link SET acessos = acessos + 5  WHERE id = 43  ┘ uma ida ao banco
 * </pre>
 * Com o cache da etapa 7, um redirecionamento com acerto de cache agora <b>não toca no banco nenhuma vez</b>.
 *
 * <h2>O preço: consistência eventual</h2>
 * O número no banco fica atrasado até 5 s em relação aos cliques reais. Para um contador de acessos tudo bem: ninguém
 * precisa do número exato no mesmo segundo. Para um saldo bancário não serviria. Esse "fica certo daqui a pouco" tem
 * nome: <b>consistência eventual</b>.
 *
 * <h2>E se a aplicação morrer?</h2>
 * <ul>
 *   <li><b>Parada normal</b> (deploy, Ctrl+C): o {@link #aoDesligar()} grava o que estava pendente antes de sair.</li>
 *   <li><b>Morte súbita</b> (falta de luz, {@code kill -9}, falta de memória): os cliques dos últimos segundos, que só
 *       estavam na memória, se perdem.</li>
 * </ul>
 * Para não perder nada, os cliques teriam que ir para algo que sobrevive à aplicação: um contador no Redis
 * ({@code INCR}) ou uma fila/log de eventos como o Kafka, que veremos num projeto futuro. É a troca de sempre:
 * <b>mais garantia custa mais infraestrutura</b>. Para um contador de cliques, perder alguns numa queda rara é
 * aceitável.
 *
 * <h2>Várias instâncias da aplicação</h2>
 * Funciona sem combinar nada entre elas: cada instância manda a SUA diferença ({@code acessos + 37}), nunca o total.
 * Somas de instâncias diferentes se acumulam certinho no banco.
 */
@Component
public class ContadorDeAcessos {

    private static final Logger log = LoggerFactory.getLogger(ContadorDeAcessos.class);

    /**
     * O comando do lote. O {@code ?} é um parâmetro: o JDBC manda o comando uma vez e os valores de cada linha à parte,
     * o que é mais rápido e impede SQL injection.
     */
    private static final String SOMAR = "UPDATE link SET acessos = acessos + ? WHERE id = ?";

    /**
     * Cliques ainda não gravados, por link. Ex.: {@code {Alvo[42, aZ3k9Qx]=37, Alvo[43, bW4m2Ty]=5}}.
     *
     * <p><b>Por que {@code ConcurrentHashMap}?</b> Centenas de requisições (threads) somam ao mesmo tempo, enquanto o
     * agendador tira valores em outra thread. Um {@code HashMap} comum corromperia os dados. O
     * {@code ConcurrentHashMap} garante que {@code merge} e {@code remove} de uma mesma chave nunca se misturam.
     */
    private final ConcurrentHashMap<Alvo, Long> pendentes = new ConcurrentHashMap<>();

    private final JdbcTemplate jdbc;
    private final CacheDeLinks cache;
    private final Counter gravados;
    private final Counter descartados;

    /**
     * {@code JdbcTemplate}: o jeito do Spring de rodar SQL direto, sem JPA. Aqui é a ferramenta certa porque o lote
     * ({@code batchUpdate}) é exatamente o que o JDBC faz bem, e não precisamos carregar nenhuma entidade.
     */
    public ContadorDeAcessos(JdbcTemplate jdbc, CacheDeLinks cache, MeterRegistry metricas) {
        this.jdbc = jdbc;
        this.cache = cache;
        this.gravados = metricas.counter("encurtador.contagem", "resultado", "gravado");
        this.descartados = metricas.counter("encurtador.contagem", "resultado", "descartado");
        // Gauge = um valor que sobe e desce (diferente do Counter, que só sobe). O Micrometer chama a função
        // toda vez que alguém lê a métrica: GET /actuator/metrics/encurtador.contagem.pendentes
        metricas.gauge("encurtador.contagem.pendentes", pendentes, mapa -> cliquesPendentes());
    }

    /**
     * Anota um clique. Chamado pelo {@code LinkService.resolver} em todo redirecionamento.
     *
     * <p>{@code merge(chave, 1, Long::sum)}: se a chave não existe, coloca 1; se existe, soma 1 ao valor atual. Tudo
     * numa operação atômica: duas threads nunca leem o mesmo valor e gravam por cima uma da outra (o "lost update"
     * da etapa 5 não acontece aqui).
     */
    public void registrar(LinkResolvido link) {
        pendentes.merge(new Alvo(link.id(), link.codigo()), 1L, Long::sum);
    }

    /**
     * Grava no banco tudo que acumulou, num lote só. O {@code @Scheduled} chama sozinho a cada
     * {@code encurtador.contagem.intervalo}; os testes chamam direto.
     *
     * <p>{@code fixedDelay} = espera o intervalo DEPOIS que a execução anterior terminou. Se o banco estiver lento e
     * uma gravação levar 8 s, a próxima não começa por cima dela. Já o {@code fixedRate} dispararia a cada 5 s no
     * relógio, mesmo com a anterior ainda rodando.
     *
     * <p><b>Como tirar os valores sem perder clique:</b> para cada chave, {@code remove(chave)} tira e devolve o valor
     * numa operação atômica. Um clique que chega no mesmo instante cai num destes dois casos:
     * <ul>
     *   <li>antes do {@code remove}: já está no valor que saiu, vai neste lote;</li>
     *   <li>depois do {@code remove}: o {@code merge} cria a chave de novo com 1, e ela vai no próximo lote.</li>
     * </ul>
     * Nos dois casos o clique é contado exatamente uma vez.
     *
     * @return quantos cliques foram enviados ao banco neste lote.
     */
    @Scheduled(fixedDelayString = "${encurtador.contagem.intervalo}")
    public long descarregar() {
        List<Alvo> alvos = new ArrayList<>();
        List<Object[]> parametros = new ArrayList<>();
        for (Alvo alvo : pendentes.keySet()) {
            Long cliques = pendentes.remove(alvo);
            if (cliques != null) {
                alvos.add(alvo);
                parametros.add(new Object[]{cliques, alvo.id()}); // na ordem dos "?": acessos + ?, id = ?
            }
        }
        if (alvos.isEmpty()) {
            return 0;
        }

        try {
            // batchUpdate manda todos os UPDATEs numa ida só ao banco e devolve, para cada um, quantas linhas mudaram.
            int[] linhasAlteradas = jdbc.batchUpdate(SOMAR, parametros);
            return conferir(alvos, parametros, linhasAlteradas);
        } catch (DataAccessException falha) {
            // Banco fora ou lento demais: devolve os cliques para a fila (somando com os que chegaram nesse meio-tempo)
            // e tenta de novo no próximo ciclo. Nada se perde enquanto a aplicação estiver de pé.
            for (int i = 0; i < alvos.size(); i++) {
                pendentes.merge(alvos.get(i), (Long) parametros.get(i)[0], Long::sum);
            }
            log.warn("Nao consegui gravar os acessos ({}). {} cliques voltaram para a fila.",
                    falha.getMostSpecificCause().getMessage(), cliquesPendentes());
            return 0;
        }
    }

    /**
     * Confere o resultado de cada UPDATE. 0 linhas = o link foi apagado do banco depois de ser clicado: os cliques são
     * descartados e o link sai do cache, para o próximo GET responder 404 em vez de seguir redirecionando.
     */
    private long conferir(List<Alvo> alvos, List<Object[]> parametros, int[] linhasAlteradas) {
        long enviados = 0;
        for (int i = 0; i < alvos.size(); i++) {
            long cliques = (Long) parametros.get(i)[0];
            if (linhasAlteradas[i] == 0) {
                descartados.increment(cliques);
                cache.remover(alvos.get(i).codigo());
                log.info("Link {} nao existe mais; {} cliques descartados", alvos.get(i).codigo(), cliques);
            } else {
                gravados.increment(cliques);
                enviados += cliques;
            }
        }
        log.debug("Lote de acessos gravado: {} links, {} cliques", alvos.size(), enviados);
        return enviados;
    }

    /**
     * Chamado pelo Spring ao desligar a aplicação (parada normal), antes de fechar a conexão com o banco: grava o
     * que estava pendente para não perder os últimos segundos de cliques.
     */
    @PreDestroy
    public void aoDesligar() {
        long enviados = descarregar();
        log.info("Aplicacao desligando: {} cliques pendentes gravados", enviados);
    }

    /** Soma de todos os cliques ainda na memória. Ex.: com {42=37, 43=5} devolve 42. */
    public long cliquesPendentes() {
        return pendentes.values().stream().mapToLong(Long::longValue).sum();
    }

    /**
     * A chave do mapa: o id (para o UPDATE) e o código (para tirar do cache se o link sumiu). Sendo um record, dois
     * {@code Alvo} com os mesmos valores são iguais ({@code equals}/{@code hashCode} gerados), então todos os cliques
     * do link 42 caem na mesma chave.
     */
    record Alvo(Long id, String codigo) {
    }
}
