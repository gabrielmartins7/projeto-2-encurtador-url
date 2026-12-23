package io.github.gabrielmartins7.encurtador.limite;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Roda ANTES do controller, em toda requisição das rotas onde foi registrado (veja {@code WebConfig}), e decide se
 * ela pode seguir.
 *
 * <p><b>Interceptor x Filter.</b> Os dois rodam antes do controller.
 * <ul>
 *   <li>O <b>Filter</b> é do Servlet (Tomcat), roda antes até do Spring MVC e não sabe qual controller vai atender.</li>
 *   <li>O <b>HandlerInterceptor</b> é do Spring MVC: já sabe a rota escolhida e, se lançar uma exceção, ela passa pelo
 *       nosso {@code @RestControllerAdvice}, então o 429 sai no mesmo formato Problem Details dos outros erros.</li>
 * </ul>
 *
 * <p>Toda resposta (permitida ou não) leva os headers do limite, para o cliente saber quanto ainda pode gastar:
 * <pre>
 *   RateLimit-Limit: 10        ← cabem 10 por janela
 *   RateLimit-Remaining: 7     ← ainda cabem 7
 *   RateLimit-Reset: 40        ← o contador zera em 40 s
 * </pre>
 * São os nomes do rascunho de padrão da IETF ("RateLimit header fields for HTTP"). Muitas APIs antigas usam
 * {@code X-RateLimit-*}, com o mesmo significado.
 *
 * <p><b>De onde vem o IP?</b> De {@code request.getRemoteAddr()}: o endereço de quem abriu a conexão TCP. NÃO lemos
 * o header {@code X-Forwarded-For} direto, porque qualquer cliente pode inventar esse header e "trocar de IP" a cada
 * requisição para fugir do limite. Atrás de um proxy confiável (nginx, load balancer), o certo é configurar
 * {@code server.forward-headers-strategy=native}: o Tomcat passa a confiar no header só quando ele vem desse proxy,
 * e o {@code getRemoteAddr()} já devolve o IP real do cliente.
 */
public class LimiteInterceptor implements HandlerInterceptor {

    private final LimitadorDeRequisicoes limitador;
    private final String grupo;
    private final int limite;

    /**
     * @param grupo  nome do contador, ex.: "criar". Cada grupo tem o seu.
     * @param limite quantas requisições por janela, ex.: 10.
     */
    public LimiteInterceptor(LimitadorDeRequisicoes limitador, String grupo, int limite) {
        this.limitador = limitador;
        this.grupo = grupo;
        this.limite = limite;
    }

    /**
     * {@code preHandle}: chamado antes do controller. Devolver {@code true} = siga em frente. Aqui, em vez de
     * devolver {@code false} (que encerraria a resposta vazia), lançamos a exceção para virar um 429 bem formatado.
     */
    @Override
    public boolean preHandle(HttpServletRequest requisicao, HttpServletResponse resposta, Object handler) {
        Consumo consumo = limitador.consumir(grupo, requisicao.getRemoteAddr(), limite);

        resposta.setHeader("RateLimit-Limit", String.valueOf(consumo.limite()));
        resposta.setHeader("RateLimit-Remaining", String.valueOf(consumo.restantes()));
        resposta.setHeader("RateLimit-Reset", String.valueOf(consumo.segundosParaZerar()));

        if (!consumo.permitido()) {
            throw new LimiteExcedidoException(grupo, consumo);
        }
        return true;
    }
}
