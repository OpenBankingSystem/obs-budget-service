package ua.obs.budget.infrastructure.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.budget.application.BudgetStore;
import ua.obs.budget.domain.*;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcBudgetStore implements BudgetStore {
    /** A transfer to an account of the shown companies is neither income nor expense. */
    private static final String EXTERNAL = " NOT EXISTS (SELECT 1 FROM budget.accounts own WHERE own.client_id = ANY(CAST(:companies AS uuid[])) AND own.iban = %s) ";
    private static final String OPERATION = "SELECT operation_id, client_id, account_id, direction, amount_minor, currency, booking_date, counterparty_iban, counterparty_name, counterparty_tax_id, purpose, article_id, manual FROM budget.operations ";
    private final JdbcClient sql;
    private final JdbcTemplate batch;
    private final JsonMapper json;
    JdbcBudgetStore(JdbcClient sql, JdbcTemplate batch, JsonMapper json) { this.sql = sql; this.batch = batch; this.json = json; }

    @Override public void provision(UUID clientId) {
        if (sql.sql("SELECT 1 FROM budget.companies WHERE client_id = ?").param(clientId).query(Integer.class).optional().isPresent()) return;
        // A concurrent request waits here for the first one and then finds everything created.
        if (sql.sql("INSERT INTO budget.companies (client_id) VALUES (?) ON CONFLICT DO NOTHING").param(clientId).update() == 0) return;
        for (var article : Article.INITIAL) createArticle(clientId, article.code(), article.name(), article.kind());
        sql.sql("INSERT INTO budget.rules (client_id, position, article_id, bank_code) SELECT client_id, 1, article_id, ? FROM budget.articles WHERE client_id = ? AND code = 'TAXES'")
                .params(Article.TREASURY_BANK_CODE, clientId).update();
    }
    @Override public void lockForRules(UUID clientId) { sql.sql("SELECT 1 FROM budget.companies WHERE client_id = ? FOR UPDATE").param(clientId).query(Integer.class).single(); }

    @Override public List<Article> articles(UUID clientId) {
        return sql.sql("SELECT article_id, code, name, kind, archived, revision FROM budget.articles WHERE client_id = ? ORDER BY kind DESC, article_id").param(clientId).query(this::article).list();
    }
    @Override public Article createArticle(UUID clientId, String code, String name, Flow kind) {
        try {
            return sql.sql("INSERT INTO budget.articles (client_id, code, name, kind) VALUES (?, ?, ?, ?) RETURNING article_id, code, name, kind, archived, revision")
                    .params(clientId, code, name, kind.name()).query(this::article).single();
        } catch (DuplicateKeyException used) { throw BudgetProblem.conflict("ARTICLE_CODE_USED"); }
    }
    @Override public Optional<Article> changeArticle(UUID clientId, UUID id, long revision, String name, boolean archived) {
        return sql.sql("UPDATE budget.articles SET name = ?, archived = ?, revision = revision + 1 WHERE client_id = ? AND article_id = ? AND revision = ? RETURNING article_id, code, name, kind, archived, revision")
                .params(name, archived, clientId, id, revision).query(this::article).optional();
    }
    private Article article(ResultSet row, int n) throws SQLException {
        return new Article(row.getObject(1, UUID.class), row.getString(2), row.getString(3), Flow.valueOf(row.getString(4)), row.getBoolean(5), row.getLong(6));
    }

    @Override public Rules rules(UUID clientId) {
        long revision = sql.sql("SELECT rules_revision FROM budget.companies WHERE client_id = ?").param(clientId).query(Long.class).single();
        return new Rules(revision, sql.sql("SELECT article_id, iban, bank_code, tax_id, phrase FROM budget.rules WHERE client_id = ? ORDER BY position").param(clientId)
                .query((row, n) -> new Rule(row.getObject(1, UUID.class), row.getString(2), row.getString(3), row.getString(4), row.getString(5))).list());
    }
    @Override public long replaceRules(UUID clientId, List<Rule> rules) {
        sql.sql("DELETE FROM budget.rules WHERE client_id = ?").param(clientId).update();
        var rows = new ArrayList<Object[]>();
        for (var rule : rules) rows.add(new Object[] {clientId, rows.size() + 1, rule.articleId(), rule.iban(), rule.bankCode(), rule.taxId(), rule.phrase()});
        batch.batchUpdate("INSERT INTO budget.rules (client_id, position, article_id, iban, bank_code, tax_id, phrase) VALUES (?, ?, ?, ?, ?, ?, ?)", rows);
        return sql.sql("UPDATE budget.companies SET rules_revision = rules_revision + 1 WHERE client_id = ? RETURNING rules_revision").param(clientId).query(Long.class).single();
    }
    @Override public int reclassify(UUID clientId, LocalDate from) {
        return sql.sql("""
                UPDATE budget.operations o SET article_id = found.article
                FROM (SELECT operation_id, budget.classify(client_id, direction, counterparty_iban, counterparty_tax_id, search_text) AS article
                      FROM budget.operations WHERE client_id = ? AND booking_date >= ? AND NOT manual) found
                WHERE o.operation_id = found.operation_id AND o.article_id IS DISTINCT FROM found.article""").params(clientId, from).update();
    }

    @Override public Plan plan(UUID clientId, YearMonth month) {
        long revision = sql.sql("SELECT revision FROM budget.plans WHERE client_id = ? AND month = ?").params(clientId, month.atDay(1)).query(Long.class).optional().orElse(0L);
        return new Plan(month, revision, sql.sql("SELECT article_id, currency, amount_minor FROM budget.plan_items WHERE client_id = ? AND month = ? ORDER BY article_id, currency").params(clientId, month.atDay(1))
                .query((row, n) -> new PlanItem(row.getObject(1, UUID.class), row.getString(2), row.getLong(3))).list());
    }
    @Override public boolean replacePlan(UUID clientId, YearMonth month, long revision, List<PlanItem> items, UUID user, Instant now) {
        var day = month.atDay(1);
        int changed = revision == 0
                ? sql.sql("INSERT INTO budget.plans (client_id, month, revision, updated_by, updated_at) VALUES (?, ?, 1, ?, ?) ON CONFLICT DO NOTHING").params(clientId, day, user, Timestamp.from(now)).update()
                : sql.sql("UPDATE budget.plans SET revision = revision + 1, updated_by = ?, updated_at = ? WHERE client_id = ? AND month = ? AND revision = ?").params(user, Timestamp.from(now), clientId, day, revision).update();
        if (changed == 0) return false;
        sql.sql("DELETE FROM budget.plan_items WHERE client_id = ? AND month = ?").params(clientId, day).update();
        batch.batchUpdate("INSERT INTO budget.plan_items (client_id, month, article_id, currency, amount_minor) VALUES (?, ?, ?, ?, ?)",
                items.stream().map(item -> new Object[] {clientId, day, item.articleId(), item.currency(), item.amountMinor()}).toList());
        return true;
    }

    @Override public void append(List<Operation> operations) {
        // Sorted, so that two consumers never wait for each other's companies in a circle.
        for (var client : new TreeSet<>(operations.stream().map(Operation::clientId).toList())) {
            provision(client);
            sql.sql("SELECT 1 FROM budget.companies WHERE client_id = ? FOR SHARE").param(client).query(Integer.class).single();
        }
        var accounts = operations.stream().collect(Collectors.toMap(Operation::accountId, Operation::clientId, (a, b) -> a, TreeMap::new));
        batch.batchUpdate("INSERT INTO budget.accounts (account_id, client_id) VALUES (?, ?) ON CONFLICT DO NOTHING", accounts.entrySet().stream().map(entry -> new Object[] {entry.getKey(), entry.getValue()}).toList());
        batch.batchUpdate("""
                INSERT INTO budget.operations (operation_id, client_id, account_id, direction, amount_minor, currency, booking_date, counterparty_iban, counterparty_name, counterparty_tax_id, purpose, search_text, article_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, budget.classify(?, ?, ?, ?, ?)) ON CONFLICT DO NOTHING""", operations.stream().map(o -> {
                    var text = Texts.searchable(o.counterpartyName(), o.purpose()); var direction = o.kind().direction();
                    return new Object[] {o.id(), o.clientId(), o.accountId(), direction, o.amountMinor(), o.currency(), o.bookingDate(), o.counterpartyIban(), o.counterpartyName(), o.counterpartyTaxId(), o.purpose(), text,
                            o.clientId(), direction, o.counterpartyIban(), o.counterpartyTaxId(), text};
                }).toList());
    }
    @Override public List<UnknownAccount> unknownAccounts(Instant now, int limit) {
        return sql.sql("SELECT client_id, account_id FROM budget.accounts WHERE iban IS NULL AND next_attempt_at <= ? ORDER BY next_attempt_at LIMIT ?").params(Timestamp.from(now), limit)
                .query((row, n) -> new UnknownAccount(row.getObject(1, UUID.class), row.getObject(2, UUID.class))).list();
    }
    @Override public void numbered(UUID accountId, String iban) { sql.sql("UPDATE budget.accounts SET iban = ? WHERE account_id = ?").params(iban, accountId).update(); }
    @Override public void retryAccount(UUID accountId, Instant at) { sql.sql("UPDATE budget.accounts SET next_attempt_at = ? WHERE account_id = ?").params(Timestamp.from(at), accountId).update(); }

    @Override public List<Sum> posted(UUID clientId, YearMonth month, Collection<UUID> companies) {
        return sql.sql("SELECT o.article_id, o.direction, o.currency, sum(o.amount_minor)::text FROM budget.operations o WHERE o.client_id = :client AND o.booking_date BETWEEN :first AND :last AND"
                        + EXTERNAL.formatted("o.counterparty_iban") + "GROUP BY 1, 2, 3")
                .param("client", clientId).param("first", month.atDay(1)).param("last", month.atEndOfMonth()).param("companies", array(companies))
                .query((row, n) -> new Sum(row.getObject(1, UUID.class), Flow.of(row.getString(2)), row.getString(3), new java.math.BigInteger(row.getString(4)))).list();
    }
    @Override public Optional<LocalDate> factsFrom(UUID clientId) {
        return sql.sql("SELECT booking_date FROM budget.operations WHERE client_id = ? ORDER BY booking_date LIMIT 1").param(clientId).query((row, n) -> row.getObject(1, LocalDate.class)).optional();
    }
    @Override public Map<Integer, UUID> classify(UUID clientId, List<PlannedPayment> payments, Collection<UUID> companies) {
        record Item(int n, String iban, String tax, String text) { }
        var items = new ArrayList<Item>();
        for (var payment : payments) items.add(new Item(items.size(), payment.counterpartyIban(), payment.counterpartyTaxId(), Texts.searchable(payment.counterpartyName(), payment.purpose())));
        var result = new TreeMap<Integer, UUID>();
        sql.sql("SELECT p.n, budget.classify(:client, 'OUTGOING', p.iban, p.tax, p.text) FROM jsonb_to_recordset(CAST(:items AS jsonb)) AS p(n int, iban varchar, tax varchar, text text) WHERE" + EXTERNAL.formatted("p.iban"))
                .param("client", clientId).param("items", json.writeValueAsString(items)).param("companies", array(companies))
                .query((ResultSet row) -> { result.put(row.getInt(1), row.getObject(2, UUID.class)); });
        return result;
    }

    @Override public Set<UUID> accounts(UUID clientId) { return Set.copyOf(sql.sql("SELECT account_id FROM budget.accounts WHERE client_id = ?").param(clientId).query(UUID.class).list()); }
    @Override public List<Operation> operations(UUID clientId, YearMonth month, Set<UUID> accounts, Optional<UUID> article, UUID before, int limit) {
        var filter = article == null ? "" : article.isEmpty() ? "AND article_id IS NULL " : "AND article_id = :article ";
        var cursor = before == null ? "" : "AND (booking_date, operation_id) < (SELECT booking_date, operation_id FROM budget.operations WHERE client_id = :client AND operation_id = :before) ";
        var query = sql.sql(OPERATION + "WHERE client_id = :client AND booking_date BETWEEN :first AND :last AND account_id = ANY(CAST(:accounts AS uuid[])) " + filter + cursor
                        + "ORDER BY booking_date DESC, operation_id DESC LIMIT :limit").param("client", clientId).param("first", month.atDay(1)).param("last", month.atEndOfMonth())
                .param("accounts", array(accounts)).param("limit", limit);
        if (article != null && article.isPresent()) query = query.param("article", article.get());
        if (before != null) query = query.param("before", before);
        return query.query(this::operation).list();
    }
    @Override public Optional<Operation> lockOperation(UUID clientId, UUID id) { return sql.sql(OPERATION + "WHERE client_id = ? AND operation_id = ? FOR UPDATE").params(clientId, id).query(this::operation).optional(); }
    @Override public void assign(UUID id, UUID articleId) { sql.sql("UPDATE budget.operations SET article_id = ?, manual = true WHERE operation_id = ?").params(articleId, id).update(); }
    @Override public void release(UUID id) {
        sql.sql("UPDATE budget.operations SET manual = false, article_id = budget.classify(client_id, direction, counterparty_iban, counterparty_tax_id, search_text) WHERE operation_id = ?").param(id).update();
    }
    private Operation operation(ResultSet row, int n) throws SQLException {
        return new Operation(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getObject(3, UUID.class), Flow.of(row.getString(4)), row.getLong(5), row.getString(6), row.getObject(7, LocalDate.class),
                row.getString(8), row.getString(9), row.getString(10), row.getString(11), row.getObject(12, UUID.class), row.getBoolean(13));
    }
    private static String array(Collection<UUID> values) { return values.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")); }
}
