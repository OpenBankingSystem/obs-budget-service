package ua.obs.budget.application;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import ua.obs.budget.domain.*;

/** Must be called inside a transaction. */
public interface BudgetStore {
    record Rules(long revision, List<Rule> rules) { }
    /** One sum of posted money; the article is null when nothing recognised it. */
    record Sum(UUID articleId, Flow kind, String currency, BigInteger amountMinor) { }
    record UnknownAccount(UUID clientId, UUID accountId) { }

    /** Creates the company with its first articles once. */
    void provision(UUID clientId);
    /** Rule changes exclude each other and the arrival of new operations. */
    void lockForRules(UUID clientId);

    List<Article> articles(UUID clientId);
    /** Throws CONFLICT for a used code. */
    Article createArticle(UUID clientId, String code, String name, Flow kind);
    /** Empty when the revision is not current. */
    Optional<Article> changeArticle(UUID clientId, UUID id, long revision, String name, boolean archived);

    Rules rules(UUID clientId);
    /** Returns the new revision. */
    long replaceRules(UUID clientId, List<Rule> rules);
    /** Applies the rules to operations from this day that nobody assigned by hand; returns how many changed. */
    int reclassify(UUID clientId, LocalDate from);

    Plan plan(UUID clientId, YearMonth month);
    /** False when the revision is not current. */
    boolean replacePlan(UUID clientId, YearMonth month, long revision, List<PlanItem> items, UUID user, Instant now);

    /** Known operations are skipped; new ones get their article from the rules. */
    void append(List<Operation> operations);
    List<UnknownAccount> unknownAccounts(Instant now, int limit);
    void numbered(UUID accountId, String iban);
    void retryAccount(UUID accountId, Instant at);

    /** Posted money of one company without transfers to accounts of any of the given companies. */
    List<Sum> posted(UUID clientId, YearMonth month, Collection<UUID> companies);
    /** First posted day known for the company. */
    Optional<LocalDate> factsFrom(UUID clientId);
    /** Article of each payment by its position; a transfer to an account of the given companies is absent, an unrecognised one maps to null. */
    Map<Integer, UUID> classify(UUID clientId, List<PlannedPayment> payments, Collection<UUID> companies);

    Set<UUID> accounts(UUID clientId);
    /** Newest first. The article filter: null for all, empty for operations without an article. */
    List<Operation> operations(UUID clientId, YearMonth month, Set<UUID> accounts, Optional<UUID> article, UUID before, int limit);
    Optional<Operation> lockOperation(UUID clientId, UUID id);
    void assign(UUID id, UUID articleId);
    /** Gives the operation back to the rules. */
    void release(UUID id);
}
