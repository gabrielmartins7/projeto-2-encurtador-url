package io.github.gabrielmartins7.encurtador;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Relógio de teste que fica parado até o teste mandar andar. O {@code Clock.fixed} do Java não anda nunca;
 * este anda quando chamamos {@link #avancar(Duration)}.
 *
 * <p>Exemplo:
 * <pre>
 *   var relogio = new RelogioAjustavel(Instant.parse("2026-12-23T12:00:00Z"));
 *   relogio.instant();                       // 2026-12-23T12:00:00Z
 *   relogio.avancar(Duration.ofSeconds(31));
 *   relogio.instant();                       // 2026-12-23T12:00:31Z
 * </pre>
 * Serve para testar coisas que dependem do tempo passar (vencimento, pausa do cache) sem {@code Thread.sleep}:
 * o teste "pula" 31 segundos em zero segundos.
 *
 * <p>{@code AtomicReference}: guarda o instante atual de forma segura entre threads (a aplicação lê o relógio em
 * várias threads de requisição enquanto o teste avança em outra).
 */
public class RelogioAjustavel extends Clock {

    private final AtomicReference<Instant> agora;

    public RelogioAjustavel(Instant inicio) {
        this.agora = new AtomicReference<>(inicio);
    }

    /** Anda o relógio para frente. Ex.: {@code avancar(Duration.ofHours(1))}. */
    public void avancar(Duration quanto) {
        agora.updateAndGet(instante -> instante.plus(quanto));
    }

    /** Põe o relógio num instante exato. Ex.: {@code ajustar(Instant.parse("2026-12-23T12:00:00Z"))}. */
    public void ajustar(Instant instante) {
        agora.set(instante);
    }

    @Override
    public Instant instant() {
        return agora.get();
    }

    // Os dois métodos abaixo são obrigatórios em Clock. Trabalhamos sempre em UTC.
    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zona) {
        return this;
    }
}
