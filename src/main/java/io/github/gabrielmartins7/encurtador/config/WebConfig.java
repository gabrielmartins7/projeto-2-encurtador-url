package io.github.gabrielmartins7.encurtador.config;

import io.github.gabrielmartins7.encurtador.limite.LimitadorDeRequisicoes;
import io.github.gabrielmartins7.encurtador.limite.LimiteInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Ajustes do Spring MVC. {@code WebMvcConfigurer} é o "ponto de extensão": implementamos só os métodos que queremos
 * mudar e o resto continua no padrão do Spring Boot.
 *
 * <p>Aqui registramos os dois limites de requisição, cada um nas suas rotas:
 * <pre>
 *   POST /shorten-url     → grupo "criar" (padrão 10 por minuto)
 *   GET  /aZ3k9Qx         → grupo "abrir" (padrão 120 por minuto)
 *   GET  /actuator/health → sem limite (o monitoramento consulta o tempo todo e não pode levar 429)
 * </pre>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final LimitadorDeRequisicoes limitador;
    private final EncurtadorProperties.Limite limite;

    public WebConfig(LimitadorDeRequisicoes limitador, EncurtadorProperties propriedades) {
        this.limitador = limitador;
        this.limite = propriedades.limite();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registro) {
        if (!limite.ativo()) {
            return; // encurtador.limite.ativo=false: nenhum interceptor, nenhuma chamada ao Redis
        }

        registro.addInterceptor(new LimiteInterceptor(limitador, "criar", limite.criar()))
                .addPathPatterns("/shorten-url");

        // "/*" = um segmento só depois da barra: casa com /aZ3k9Qx, não casa com /actuator/health (dois segmentos).
        // O /actuator sozinho (um segmento) e o /shorten-url (que já tem o limite dele) ficam de fora.
        // Repare que /naoTem1 (404) também gasta: é assim que quem chuta códigos é freado.
        registro.addInterceptor(new LimiteInterceptor(limitador, "abrir", limite.abrir()))
                .addPathPatterns("/*")
                .excludePathPatterns("/shorten-url", "/actuator", "/actuator/**");
    }
}
