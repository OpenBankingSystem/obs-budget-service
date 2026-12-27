-- A row appears with the first operation or request of a company; its lock orders classification and rule changes.
CREATE TABLE budget.companies (
    client_id UUID PRIMARY KEY,
    rules_revision BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE budget.articles (
    article_id UUID PRIMARY KEY DEFAULT uuidv7(),
    client_id UUID NOT NULL REFERENCES budget.companies,
    -- The same code in several companies is one line of their common report.
    code VARCHAR(32) NOT NULL,
    name VARCHAR(140) NOT NULL,
    kind VARCHAR(8) NOT NULL CHECK (kind IN ('INCOME','EXPENSE')),
    archived BOOLEAN NOT NULL DEFAULT false,
    revision BIGINT NOT NULL DEFAULT 1,
    UNIQUE (client_id, code),
    UNIQUE (article_id, client_id)
);

-- The first matching rule in order of position wins; every filled criterion must match.
CREATE TABLE budget.rules (
    client_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK (position > 0),
    article_id UUID NOT NULL,
    iban VARCHAR(34),
    bank_code VARCHAR(6),
    tax_id VARCHAR(20),
    -- Lower case; compared with the counterparty name and the purpose.
    phrase VARCHAR(140),
    PRIMARY KEY (client_id, position),
    FOREIGN KEY (article_id, client_id) REFERENCES budget.articles (article_id, client_id),
    CHECK (num_nonnulls(iban, bank_code, tax_id, phrase) > 0)
);

CREATE TABLE budget.plans (
    client_id UUID NOT NULL REFERENCES budget.companies,
    month DATE NOT NULL CHECK (extract(day FROM month) = 1),
    revision BIGINT NOT NULL,
    updated_by UUID NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (client_id, month)
);
CREATE TABLE budget.plan_items (
    client_id UUID NOT NULL,
    month DATE NOT NULL,
    article_id UUID NOT NULL,
    currency VARCHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (client_id, month, article_id, currency),
    FOREIGN KEY (client_id, month) REFERENCES budget.plans ON DELETE CASCADE,
    FOREIGN KEY (article_id, client_id) REFERENCES budget.articles (article_id, client_id)
);

-- Accounts seen in operations. The number is read from the Account service later and shows transfers between own accounts.
CREATE TABLE budget.accounts (
    account_id UUID PRIMARY KEY,
    client_id UUID NOT NULL,
    iban VARCHAR(34),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT '-infinity'
);
CREATE INDEX accounts_iban ON budget.accounts (client_id, iban);
CREATE INDEX accounts_unknown ON budget.accounts (next_attempt_at) WHERE iban IS NULL;

CREATE TABLE budget.operations (
    operation_id UUID PRIMARY KEY,
    client_id UUID NOT NULL REFERENCES budget.companies,
    account_id UUID NOT NULL REFERENCES budget.accounts,
    direction VARCHAR(8) NOT NULL CHECK (direction IN ('INCOMING','OUTGOING')),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency VARCHAR(3) NOT NULL,
    booking_date DATE NOT NULL,
    counterparty_iban VARCHAR(34),
    counterparty_name VARCHAR(255),
    counterparty_tax_id VARCHAR(20),
    purpose VARCHAR(2048),
    search_text TEXT NOT NULL,
    article_id UUID,
    -- Set by a person; rules never change it.
    manual BOOLEAN NOT NULL DEFAULT false,
    FOREIGN KEY (article_id, client_id) REFERENCES budget.articles (article_id, client_id)
);
CREATE INDEX operations_month ON budget.operations (client_id, booking_date DESC, operation_id DESC);

-- The only definition of how an article is chosen: for posted operations and for payments that are only planned.
CREATE FUNCTION budget.classify(company UUID, flow VARCHAR, party_iban VARCHAR, party_tax_id VARCHAR, party_text TEXT) RETURNS UUID
LANGUAGE sql STABLE AS $$
    SELECT r.article_id FROM budget.rules r JOIN budget.articles a ON a.article_id = r.article_id
    WHERE r.client_id = company AND NOT a.archived AND a.kind = CASE flow WHEN 'INCOMING' THEN 'INCOME' ELSE 'EXPENSE' END
      AND (r.iban IS NULL OR r.iban = party_iban)
      AND (r.bank_code IS NULL OR party_iban LIKE 'UA%' AND r.bank_code = substring(party_iban FROM 5 FOR 6))
      AND (r.tax_id IS NULL OR r.tax_id = party_tax_id)
      AND (r.phrase IS NULL OR position(r.phrase IN party_text) > 0)
    ORDER BY r.position LIMIT 1
$$;

-- Read and written by ua.obs.messaging.AuditOutboxStore.
CREATE TABLE budget.audit_outbox (
    sequence BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id UUID NOT NULL UNIQUE,
    partition_key VARCHAR(200) NOT NULL,
    payload TEXT NOT NULL CHECK (octet_length(payload) <= 65536),
    state VARCHAR(12) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','LEASED','PUBLISHED')),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    lease_owner UUID,
    lease_until TIMESTAMPTZ,
    published_at TIMESTAMPTZ,
    CHECK ((state = 'LEASED') = (lease_owner IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((state = 'PUBLISHED') = (published_at IS NOT NULL))
);
CREATE INDEX audit_outbox_due ON budget.audit_outbox (available_at,sequence) WHERE state <> 'PUBLISHED';
CREATE INDEX audit_outbox_key ON budget.audit_outbox (partition_key,sequence) WHERE state <> 'PUBLISHED';
