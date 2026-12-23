package io.github.gabrielmartins7.encurtador.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Registra o relógio da aplicação como um bean, igual ao projeto 1.
 *
 * <p>Por quê: em vez de chamar {@code Instant.now()} espalhado pelo código, o service pede um {@link Clock}
 * no construtor e chama {@code Instant.now(relogio)}. Nos testes dá para trocar por um relógio parado
 * ({@code Clock.fixed(...)}) e testar "o link vence daqui a 30 dias" sem esperar 30 dias.
 */
@Configuration
public class RelogioConfig {

    /** Relógio real, em UTC. UTC evita confusão com fuso e horário de verão; o banco guarda TIMESTAMPTZ. */
    @Bean
    public Clock relogio() {
        return Clock.systemUTC();
    }
}
