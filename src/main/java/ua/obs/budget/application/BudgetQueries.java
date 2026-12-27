package ua.obs.budget.application;

import java.math.BigInteger;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.budget.application.CustomerAccess.Permission;
import ua.obs.budget.domain.*;

/** Reports and warnings. Other services are asked outside database transactions. */
@Service
public class BudgetQueries {
    private static final ZoneId KYIV = ZoneId.of("Europe/Kyiv");
    private static final int MAX_COMPANIES = 50;
    private static final int MAX_CHECKED = 500;
    /** hiddenAccounts have movements the person may not see; the totals of the report still include them. */
    public record OperationPage(List<Operation> operations, int hiddenAccounts, UUID next) { }
    public record CompanyReport(UUID companyId, String name, Report report) { }
    public record CompaniesReport(YearMonth month, List<Line> totals, List<CompanyReport> companies) { }
    /** skipped counts named payments that are unknown or go to an own account. */
    public record Check(List<Impact> impacts, int skipped, boolean pendingComplete) { }
    private record Key(UUID article, Flow kind, String currency) { }
    private record Pending(List<PlannedPayment> payments, boolean available, boolean complete) { }

    private final BudgetStore store;
    private final CustomerAccess access;
    private final OutgoingPayments payments;
    private final TransactionOperations tx;
    private final Clock clock;

    public BudgetQueries(BudgetStore store, CustomerAccess access, OutgoingPayments payments, TransactionOperations tx, Clock clock) {
        this.store = store; this.access = access; this.payments = payments; this.tx = tx; this.clock = clock;
    }

    static YearMonth month(Clock clock) { return YearMonth.now(clock.withZone(KYIV)); }
    static void requireMonth(YearMonth month, Clock clock) {
        if (month == null || Math.abs(java.time.temporal.ChronoUnit.MONTHS.between(month(clock), month)) > 60) throw BudgetProblem.invalid("INVALID_MONTH");
    }

    public List<Article> articles(Actor actor) { return read(actor, () -> store.articles(actor.clientId())); }
    public BudgetStore.Rules rules(Actor actor) { return read(actor, () -> store.rules(actor.clientId())); }
    public Plan plan(Actor actor, YearMonth month) { requireMonth(month, clock); return read(actor, () -> store.plan(actor.clientId(), month)); }

    public Report report(Actor actor, YearMonth month) {
        requireMonth(month, clock);
        access.require(actor, Permission.READ);
        return report(actor.clientId(), month, List.of(actor.clientId()), pending(actor.clientId(), month));
    }

    /** One view of the companies whose budgets the person may read; transfers between them are not counted. */
    public CompaniesReport companies(Actor actor, YearMonth month, Set<UUID> requested) {
        requireMonth(month, clock);
        var own = access.companies(actor);
        if (!own.stream().map(company -> company.actor().clientId()).collect(Collectors.toSet()).containsAll(requested)) throw BudgetProblem.forbidden("ACCESS_DENIED");
        var visible = own.stream().filter(company -> requested.isEmpty() || requested.contains(company.actor().clientId()))
                .filter(company -> access.allowed(company.actor(), Permission.READ)).toList();
        if (visible.size() > MAX_COMPANIES) throw BudgetProblem.invalid("TOO_MANY_COMPANIES");
        var ids = visible.stream().map(company -> company.actor().clientId()).toList();
        var reports = visible.stream().map(company -> new CompanyReport(company.actor().clientId(), company.name(),
                report(company.actor().clientId(), month, ids, pending(company.actor().clientId(), month)))).toList();
        var totals = new TreeMap<String, Line>();
        for (var company : reports) for (var line : company.report().lines())
            totals.merge(line.kind() + "|" + (line.code() == null ? "~" : line.code()) + "|" + line.currency(),
                    new Line(null, line.code(), line.name(), line.kind(), line.currency(), line.plannedMinor(), line.actualMinor(), line.pendingMinor()), Line::plus);
        return new CompaniesReport(month, List.copyOf(totals.values()), reports);
    }

    /** Warns about saved payments, or about payments that are only being typed. */
    public Check check(Actor actor, Set<UUID> ids, List<PlannedPayment> typed) {
        if (ids.isEmpty() == typed.isEmpty() || ids.size() > MAX_CHECKED || typed.size() > MAX_CHECKED) throw BudgetProblem.invalid("INVALID_CHECK");
        for (var payment : typed) {
            if (payment.amountMinor() == null || payment.amountMinor() < 1) throw BudgetProblem.invalid("INVALID_AMOUNT");
            Texts.currency(payment.currency());
        }
        access.require(actor, Permission.READ);
        var client = actor.clientId();
        // An unfinished draft without an amount changes nothing yet.
        var checked = ids.isEmpty() ? typed : payments.named(client, ids).stream().filter(payment -> payment.amountMinor() != null && !payment.currency().isEmpty()).toList();
        var articles = classify(client, checked, List.of(client));
        var groups = new TreeMap<YearMonth, Map<Key, List<PlannedPayment>>>();
        articles.forEach((index, article) -> groups.computeIfAbsent(due(checked.get(index)), month -> new LinkedHashMap<>())
                .computeIfAbsent(new Key(article, Flow.EXPENSE, checked.get(index).currency()), key -> new ArrayList<>()).add(checked.get(index)));
        var impacts = new ArrayList<Impact>();
        var all = unposted(client);
        for (var month : groups.keySet()) {
            // Payments that are already signed must not be counted twice.
            var others = new Pending(all.payments().stream().filter(payment -> !ids.contains(payment.id()) && due(payment).equals(month)).toList(), all.available(), all.complete());
            var lines = report(client, month, List.of(client), others).lines().stream().collect(Collectors.toMap(line -> new Key(line.articleId(), line.kind(), line.currency()), line -> line));
            groups.get(month).forEach((key, found) -> impacts.add(Impact.of(month, lines.getOrDefault(key, empty(client, key, others)), found.size(),
                    found.stream().map(payment -> BigInteger.valueOf(payment.amountMinor())).reduce(BigInteger.ZERO, BigInteger::add))));
        }
        int expected = ids.isEmpty() ? typed.size() : ids.size();
        return new Check(List.copyOf(impacts), expected - articles.size(), all.complete());
    }

    public OperationPage operations(Actor actor, YearMonth month, Optional<UUID> article, UUID before, int size) {
        requireMonth(month, clock);
        if (size < 1 || size > 200) throw BudgetProblem.invalid("INVALID_PAGE_SIZE");
        var known = read(actor, () -> store.accounts(actor.clientId()));
        var readable = known.isEmpty() ? Set.<UUID>of() : access.readableAccounts(actor, known);
        var found = readable.isEmpty() ? List.<Operation>of() : tx.execute(status -> store.operations(actor.clientId(), month, readable, article, before, size + 1));
        boolean more = found.size() > size;
        return new OperationPage(more ? found.subList(0, size) : found, known.size() - readable.size(), more ? found.get(size - 1).id() : null);
    }

    private Report report(UUID client, YearMonth month, Collection<UUID> companies, Pending pending) {
        var waiting = new HashMap<Key, BigInteger>();
        classify(client, pending.payments(), companies).forEach((index, article) -> { var payment = pending.payments().get(index);
            waiting.merge(new Key(article, Flow.EXPENSE, payment.currency()), BigInteger.valueOf(payment.amountMinor()), BigInteger::add); });
        return tx.execute(status -> {
            var articles = store.articles(client).stream().collect(Collectors.toMap(Article::id, article -> article));
            var planned = new HashMap<Key, BigInteger>(); var actual = new HashMap<Key, BigInteger>();
            for (var item : store.plan(client, month).items()) planned.put(new Key(item.articleId(), articles.get(item.articleId()).kind(), item.currency()), BigInteger.valueOf(item.amountMinor()));
            for (var sum : store.posted(client, month, companies)) actual.merge(new Key(sum.articleId(), sum.kind(), sum.currency()), sum.amountMinor(), BigInteger::add);
            var keys = new HashSet<Key>(planned.keySet()); keys.addAll(actual.keySet()); keys.addAll(waiting.keySet());
            var lines = keys.stream().map(key -> { var article = key.article() == null ? null : articles.get(key.article());
                        return new Line(key.article(), article == null ? null : article.code(), article == null ? null : article.name(), key.kind(), key.currency(), planned.get(key),
                                actual.getOrDefault(key, BigInteger.ZERO), waiting(key, waiting, pending)); })
                    .sorted(Comparator.comparing(Line::kind).thenComparing(Line::name, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(Line::currency)).toList();
            return new Report(month, lines, store.factsFrom(client).orElse(null), pending.complete());
        });
    }
    private Line empty(UUID client, Key key, Pending pending) {
        var article = key.article() == null ? null : tx.execute(status -> store.articles(client)).stream().filter(found -> found.id().equals(key.article())).findFirst().orElseThrow();
        return new Line(key.article(), article == null ? null : article.code(), article == null ? null : article.name(), key.kind(), key.currency(), null, BigInteger.ZERO, waiting(key, Map.of(), pending));
    }
    private static BigInteger waiting(Key key, Map<Key, BigInteger> sums, Pending pending) {
        return key.kind() == Flow.EXPENSE && !pending.available() ? null : sums.getOrDefault(key, BigInteger.ZERO);
    }

    private Pending pending(UUID client, YearMonth month) {
        // Money still on its way is spent in this month at the earliest.
        if (month.isBefore(month(clock))) return new Pending(List.of(), true, true);
        var all = unposted(client);
        return new Pending(all.payments().stream().filter(payment -> due(payment).equals(month)).toList(), all.available(), all.complete());
    }
    /** An outage of the Payment service leaves the plan and the posted money readable. */
    private Pending unposted(UUID client) {
        try {
            var found = payments.unposted(client);
            return new Pending(found.payments().stream().filter(payment -> payment.amountMinor() != null).toList(), true, found.complete());
        } catch (BudgetProblem problem) {
            if (problem.kind() != BudgetProblem.Kind.UNAVAILABLE) throw problem;
            return new Pending(List.of(), false, false);
        }
    }
    private YearMonth due(PlannedPayment payment) {
        var current = month(clock); LocalDate date = payment.date();
        return date == null || YearMonth.from(date).isBefore(current) ? current : YearMonth.from(date);
    }
    private Map<Integer, UUID> classify(UUID client, List<PlannedPayment> list, Collection<UUID> companies) {
        return tx.execute(status -> { store.provision(client); return list.isEmpty() ? Map.of() : store.classify(client, list, companies); });
    }
    private <T> T read(Actor actor, java.util.function.Supplier<T> query) {
        access.require(actor, Permission.READ);
        return tx.execute(status -> { store.provision(actor.clientId()); return query.get(); });
    }
}
