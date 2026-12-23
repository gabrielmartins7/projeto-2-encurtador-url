package io.github.gabrielmartins7.encurtador.contagem;

import io.github.gabrielmartins7.encurtador.RedisDeTeste;
import io.github.gabrielmartins7.encurtador.TestcontainersConfiguration;
import io.github.gabrielmartins7.encurtador.model.Link;
import io.github.gabrielmartins7.encurtador.repository.LinkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Prova que o {@code @Scheduled} funciona de verdade: os cliques chegam ao banco SOZINHOS, sem o teste chamar
 * {@code descarregar()}.
 *
 * <p>O intervalo cai para 100 ms só neste teste (o {@code properties} vence o application.properties), para não
 * esperar os 5 s do padrão. Também confere que o Spring entende o formato "100ms" no {@code fixedDelayString}: se
 * não entendesse, a aplicação nem subiria.
 *
 * <p>Este teste usa o relógio real (sem {@code @TestBean}), porque o agendador do Spring roda no tempo real.
 */
@SpringBootTest(properties = "encurtador.contagem.intervalo=100ms")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ContagemAgendadaTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    LinkRepository repositorio;

    @Autowired
    StringRedisTemplate redis;

    @Test
    void oAgendadorGravaOsCliquesSozinho() throws Exception {
        repositorio.deleteAll();
        RedisDeTeste.limpar(redis);
        Instant agora = Instant.now();
        repositorio.saveAndFlush(new Link("Agenda1", "https://exemplo.com", agora, agora.plus(Duration.ofDays(1))));

        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/Agenda1")).andExpect(status().isFound());
        }

        // Espera até 5 s o número aparecer no banco, conferindo a cada 50 ms. Não dá para checar "na hora": o lote
        // roda em outra thread, no tempo dele. (Bibliotecas como o Awaitility fazem esse "espere até" com mais
        // recursos; aqui um laço simples basta.)
        long limite = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        long acessos = 0;
        while (System.nanoTime() < limite) {
            acessos = repositorio.findByCodigo("Agenda1").orElseThrow().getAcessos();
            if (acessos == 3) {
                break;
            }
            Thread.sleep(50);
        }
        assertThat(acessos).isEqualTo(3);
    }
}
