-- Cada linha é um link encurtado.
CREATE TABLE link (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    codigo       VARCHAR(10)   NOT NULL,
    url_original VARCHAR(2048) NOT NULL,
    criado_em    TIMESTAMPTZ   NOT NULL,
    expira_em    TIMESTAMPTZ   NOT NULL,
    acessos      BIGINT        NOT NULL DEFAULT 0,

    -- Dois links nunca podem ter o mesmo código. O índice único é a garantia
    -- final contra colisão, mesmo com duas requisições ao mesmo tempo.
    CONSTRAINT uk_link_codigo UNIQUE (codigo),

    -- Regra do desafio, também no banco: de 5 a 10 letras ou números.
    CONSTRAINT ck_link_codigo CHECK (codigo ~ '^[A-Za-z0-9]{5,10}$'),

    CONSTRAINT ck_link_validade CHECK (expira_em > criado_em)
);

-- Para a futura limpeza dos links vencidos (WHERE expira_em < now()).
CREATE INDEX ix_link_expira_em ON link (expira_em);
