// =====================================================================================================================
// Teste de carga do GET /{codigo} (o redirecionamento) com o k6.
//
// O k6 é uma ferramenta de teste de carga da Grafana Labs. O teste é um script JavaScript, mas quem roda é o próprio
// k6 (escrito em Go), não o Node.js. Por isso os imports são do k6 ('k6/http', 'k6/execution'...) e não do npm.
//
// O que este script faz:
//   1. setup()      → cria QTD_LINKS links pelo POST /shorten-url e guarda os códigos.
//   2. aquecimento  → 15 s de tráfego que NÃO entra no resultado (JIT da JVM, pool de conexões, cache enchendo).
//   3. medicao      → TAXA requisições por segundo durante DURACAO, sorteando um código a cada requisição.
//   4. handleSummary → grava o resultado em carga/resultados/<CENARIO>.json e imprime um resumo.
//
// Como rodar (de dentro da pasta do projeto, com a aplicação no ar e ENCURTADOR_LIMITE_ATIVO=false):
//   k6 run -e CENARIO=com-cache carga/redirecionar.js
//   k6 run -e CENARIO=sem-cache carga/redirecionar.js       (com a aplicação subida com ENCURTADOR_CACHE_ATIVO=false)
//
// Variáveis (todas opcionais, passadas com -e NOME=valor):
//   BASE_URL  = http://localhost:8080   onde a aplicação está
//   CENARIO   = teste                   nome do arquivo de resultado
//   TAXA      = 500                     requisições por segundo na medição
//   DURACAO   = 60s                     duração da medição
//   QTD_LINKS = 200                     quantos links criar no setup
// =====================================================================================================================

import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

// __ENV: as variáveis passadas com -e. O "||" dá o valor padrão quando a variável não veio.
const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const CENARIO = __ENV.CENARIO || 'teste';
const TAXA = Number(__ENV.TAXA || 500);
const DURACAO = __ENV.DURACAO || '60s';
const QTD_LINKS = Number(__ENV.QTD_LINKS || 200);

export const options = {
  // -------------------------------------------------------------------------------------------------------------------
  // Cenários. Usamos o executor "constant-arrival-rate" (taxa de chegada constante): o k6 dispara TAXA requisições
  // por segundo, aconteça o que acontecer, abrindo mais usuários virtuais (VUs) se as respostas demorarem.
  //
  // Por que não o modo simples "50 VUs em loop"? Nesse modo cada VU só manda a próxima requisição quando a anterior
  // volta. Se a API ficar lenta, o k6 manda MENOS requisições e a lentidão some do resultado, porque as requisições
  // que teriam esperado nunca foram feitas. Esse erro de medição tem nome: "coordinated omission". Usuários de
  // verdade não esperam o servidor responder aos outros para clicar; por isso a taxa fixa (modelo "aberto") é a
  // medida honesta de latência.
  // -------------------------------------------------------------------------------------------------------------------
  scenarios: {
    aquecimento: {
      executor: 'constant-arrival-rate',
      rate: 200,               // 200 requisições...
      timeUnit: '1s',          // ...por segundo
      duration: '15s',
      preAllocatedVUs: 20,     // VUs criados de antemão (criar no meio do teste também custa)
      maxVUs: 100,             // teto, caso a API demore e precise de mais VUs para manter a taxa
      tags: { fase: 'aquecimento' }, // toda métrica deste cenário leva a tag fase=aquecimento
    },
    medicao: {
      executor: 'constant-arrival-rate',
      startTime: '15s',        // começa quando o aquecimento acaba
      rate: TAXA,
      timeUnit: '1s',
      duration: DURACAO,
      preAllocatedVUs: 50,
      maxVUs: 300,
      tags: { fase: 'medicao' },
    },
  },

  // -------------------------------------------------------------------------------------------------------------------
  // Thresholds (limiares): critérios de aprovação. Se algum falhar, o k6 termina com código de erro (útil numa
  // esteira de CI). As métricas com {fase:medicao} são "submétricas": só as requisições da medição, sem o setup e sem
  // o aquecimento.
  //   http_req_duration = tempo total da requisição (envio + espera + recebimento).
  //   p(95)<50          = 95% das requisições em menos de 50 ms.
  //   checks rate>0.99  = mais de 99% das respostas foram 302.
  // -------------------------------------------------------------------------------------------------------------------
  thresholds: {
    'http_req_duration{fase:medicao}': ['p(95)<50'],
    'checks{fase:medicao}': ['rate>0.99'],
    'http_req_failed{fase:medicao}': ['rate<0.01'],
  },

  // Quais estatísticas o resumo mostra para as métricas de tempo. med = mediana (p50).
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

// ---------------------------------------------------------------------------------------------------------------------
// setup(): roda UMA vez, antes dos cenários. O que ela devolve é entregue a cada execução da função default.
// Aqui cria os links pela própria API, como um usuário faria.
// ---------------------------------------------------------------------------------------------------------------------
export function setup() {
  const codigos = [];
  for (let i = 0; i < QTD_LINKS; i++) {
    const resposta = http.post(
      `${BASE_URL}/shorten-url`,
      JSON.stringify({ url: `https://exemplo.com/pagina/${i}` }),
      { headers: { 'Content-Type': 'application/json' } },
    );

    // 429 aqui = o limite de requisições (etapa 8) está ligado. Sem desligar, o teste mediria o limite, não a API.
    if (resposta.status === 429) {
      exec.test.abort('Recebi 429 no setup: suba a aplicação com ENCURTADOR_LIMITE_ATIVO=false');
    }
    if (resposta.status !== 200) {
      exec.test.abort(`POST /shorten-url devolveu ${resposta.status}: a aplicação está no ar em ${BASE_URL}?`);
    }

    // A resposta é {"url": "http://localhost:8080/aZ3k9Qx", ...}: o código é o que vem depois da última "/".
    const urlCurta = resposta.json('url');
    codigos.push(urlCurta.substring(urlCurta.lastIndexOf('/') + 1));
  }
  console.log(`setup: ${codigos.length} links criados`);
  return { codigos };
}

// ---------------------------------------------------------------------------------------------------------------------
// default: o que cada "usuário virtual" faz a cada iteração. Recebe o retorno do setup().
// ---------------------------------------------------------------------------------------------------------------------
export default function (dados) {
  // Sorteio uniforme: todo link tem a mesma chance. No mundo real o tráfego é concentrado (poucos links recebem
  // quase todos os cliques), o que deixa o cache ainda mais eficiente do que aqui.
  const codigo = dados.codigos[Math.floor(Math.random() * dados.codigos.length)];

  const resposta = http.get(`${BASE_URL}/${codigo}`, {
    // redirects: 0 = NÃO seguir o 302. Sem isso o k6 iria até https://exemplo.com e mediríamos a internet, não a API.
    redirects: 0,
    // Agrupa todas as URLs (/aZ3k9Qx, /bW4m2Ty...) sob um nome só no resultado, em vez de 200 linhas separadas.
    tags: { name: 'GET /{codigo}' },
  });

  // check: confere a resposta e conta acertos/erros na métrica "checks". Não interrompe o teste.
  check(resposta, {
    'status 302': (r) => r.status === 302,
    'tem Location': (r) => r.headers['Location'] !== undefined,
  });
}

// ---------------------------------------------------------------------------------------------------------------------
// handleSummary: roda no fim e decide o que fazer com o resultado. Devolve um objeto { destino: conteúdo }:
// "stdout" é o terminal; qualquer outro nome é um arquivo.
// ---------------------------------------------------------------------------------------------------------------------
export function handleSummary(dados) {
  const tempo = dados.metrics['http_req_duration{fase:medicao}'].values;
  const requisicoes = dados.metrics['http_reqs'].values;
  const checks = dados.metrics['checks{fase:medicao}'].values;
  const ms = (valor) => `${valor.toFixed(2)} ms`;

  const resumo = [
    '',
    `===== Resultado: ${CENARIO} (${TAXA} req/s por ${DURACAO}, ${QTD_LINKS} links) =====`,
    `  mediana (p50): ${ms(tempo.med)}`,
    `  p90:           ${ms(tempo['p(90)'])}`,
    `  p95:           ${ms(tempo['p(95)'])}`,
    `  p99:           ${ms(tempo['p(99)'])}`,
    `  máximo:        ${ms(tempo.max)}`,
    `  requisições:   ${requisicoes.count} no total (${requisicoes.rate.toFixed(0)}/s, contando setup e aquecimento)`,
    `  respostas 302: ${(checks.rate * 100).toFixed(2)}%`,
    `  arquivo:       carga/resultados/${CENARIO}.json`,
    '',
  ].join('\n');

  return {
    stdout: resumo,
    [`carga/resultados/${CENARIO}.json`]: JSON.stringify(dados, null, 2),
  };
}
