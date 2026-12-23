package io.github.gabrielmartins7.encurtador;

import org.springframework.boot.SpringApplication;

public class TestEncurtadorApplication {

	public static void main(String[] args) {
		SpringApplication.from(EncurtadorApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
