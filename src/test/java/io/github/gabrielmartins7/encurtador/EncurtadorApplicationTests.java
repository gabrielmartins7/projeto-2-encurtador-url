package io.github.gabrielmartins7.encurtador;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EncurtadorApplicationTests {

	@Test
	void contextLoads() {
	}

}
