package io.github.gabrielmartins7.encurtador;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Ponto de entrada da aplicação.
 *
 * <ul>
 *   <li>{@code @SpringBootApplication}: liga a autoconfiguração (o Spring olha as dependências do pom e
 *       configura sozinho banco, Redis, Flyway, servidor web...) e procura componentes
 *       ({@code @Service}, {@code @RestController}, {@code @Configuration}) a partir deste pacote.</li>
 *   <li>{@code @ConfigurationPropertiesScan}: procura classes/records com {@code @ConfigurationProperties}
 *       (no nosso caso, {@code EncurtadorProperties}) e as registra como beans, já preenchidas com os valores
 *       do application.properties. É o mesmo que fizemos no projeto 1.</li>
 *   <li>{@code @EnableScheduling}: liga o agendador do Spring, que roda os métodos com {@code @Scheduled} sozinho,
 *       de tempos em tempos (o {@code ContadorDeAcessos.descarregar}, a cada 5 s). Sem esta anotação o
 *       {@code @Scheduled} é simplesmente ignorado, sem erro nenhum.</li>
 * </ul>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class EncurtadorApplication {

	public static void main(String[] args) {
		SpringApplication.run(EncurtadorApplication.class, args);
	}

}
