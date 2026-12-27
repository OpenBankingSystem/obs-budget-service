package ua.obs.budget.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.budget.application.BudgetAudit.Change;
import ua.obs.budget.application.CustomerAccess.Permission;
import ua.obs.budget.domain.*;

/** Everything a person changes. Money is never moved or stopped here. */
@Service
public class BudgetCommands {
    private static final int MAX_ARTICLES = 200;
    public record RulesChange(BudgetStore.Rules rules, int changedOperations) { }
    private final BudgetStore store;
    private final CustomerAccess access;
    private final BudgetAudit audit;
    private final TransactionOperations tx;
    private final Clock clock;

    public BudgetCommands(BudgetStore store, CustomerAccess access, BudgetAudit audit, TransactionOperations tx, Clock clock) {
        this.store = store; this.access = access; this.audit = audit; this.tx = tx; this.clock = clock;
    }

    public Article createArticle(Actor actor, String code, String name, Flow kind) {
        return change(actor, Change.ARTICLE_CREATED, () -> {
            if (kind == null) throw BudgetProblem.invalid("ARTICLE_KIND_REQUIRED");
            var checkedCode = Article.code(code); var checkedName = Article.name(name);
            store.lockForRules(actor.clientId());
            if (store.articles(actor.clientId()).size() >= MAX_ARTICLES) throw BudgetProblem.invalid("TOO_MANY_ARTICLES");
            var created = store.createArticle(actor.clientId(), checkedCode, checkedName, kind);
            audit.changed(actor, Change.ARTICLE_CREATED, created.id(), created.revision());
            return created;
        });
    }
    /** An archived article gets no new operations or plans; what it has stays. */
    public Article changeArticle(Actor actor, UUID id, long revision, String name, boolean archived) {
        return change(actor, Change.ARTICLE_CHANGED, () -> {
            var checkedName = Article.name(name);
            store.lockForRules(actor.clientId());
            article(actor, id);
            var changed = store.changeArticle(actor.clientId(), id, revision, checkedName, archived).orElseThrow(BudgetCommands::revision);
            audit.changed(actor, Change.ARTICLE_CHANGED, id, changed.revision());
            return changed;
        });
    }
    /** Replaces the whole ordered list. Without applyFrom only operations of the current month are looked at again. */
    public RulesChange replaceRules(Actor actor, long revision, List<Rule> rules, LocalDate applyFrom) {
        return change(actor, Change.RULES_REPLACED, () -> {
            var checked = Rule.checked(rules); var current = BudgetQueries.month(clock);
            var from = applyFrom == null ? current.atDay(1) : applyFrom;
            if (from.isBefore(current.minusMonths(12).atDay(1))) throw BudgetProblem.invalid("APPLY_FROM_TOO_EARLY");
            store.lockForRules(actor.clientId());
            if (store.rules(actor.clientId()).revision() != revision) throw revision();
            known(actor, checked.stream().map(Rule::articleId).toList());
            long next = store.replaceRules(actor.clientId(), checked);
            int changed = store.reclassify(actor.clientId(), from);
            audit.changed(actor, Change.RULES_REPLACED, actor.clientId(), next);
            return new RulesChange(new BudgetStore.Rules(next, checked), changed);
        });
    }
    public Plan replacePlan(Actor actor, YearMonth month, long revision, List<PlanItem> items) {
        return change(actor, Change.PLAN_REPLACED, () -> plan(actor, month, revision, PlanItem.checked(items)));
    }
    /** Fills an empty month; an existing plan is never overwritten by a copy. */
    public Plan copyPlan(Actor actor, YearMonth from, YearMonth to) {
        return change(actor, Change.PLAN_REPLACED, () -> {
            if (!store.plan(actor.clientId(), to).items().isEmpty()) throw BudgetProblem.conflict("PLAN_NOT_EMPTY");
            var archived = store.articles(actor.clientId()).stream().filter(Article::archived).map(Article::id).collect(Collectors.toSet());
            var items = store.plan(actor.clientId(), from).items().stream().filter(item -> !archived.contains(item.articleId())).toList();
            if (items.isEmpty()) throw BudgetProblem.conflict("SOURCE_PLAN_EMPTY");
            return plan(actor, to, store.plan(actor.clientId(), to).revision(), items);
        });
    }
    /** A person's choice wins over every rule. A null article gives the operation back to the rules. */
    public Operation assign(Actor actor, UUID operationId, UUID articleId) {
        return change(actor, Change.OPERATION_ASSIGNED, () -> {
            var operation = store.lockOperation(actor.clientId(), operationId).orElseThrow(BudgetCommands::missingOperation);
            // A hidden account's movement must not be distinguishable from a missing one.
            if (access.readableAccounts(actor, List.of(operation.accountId())).isEmpty()) throw missingOperation();
            if (articleId == null) store.release(operationId);
            else {
                var article = article(actor, articleId);
                if (article.archived()) throw BudgetProblem.conflict("ARTICLE_ARCHIVED");
                if (article.kind() != operation.kind()) throw BudgetProblem.conflict("ARTICLE_KIND_MISMATCH");
                store.assign(operationId, articleId);
            }
            audit.changed(actor, Change.OPERATION_ASSIGNED, operationId, 1);
            return store.lockOperation(actor.clientId(), operationId).orElseThrow();
        });
    }

    private Plan plan(Actor actor, YearMonth month, long revision, List<PlanItem> items) {
        BudgetQueries.requireMonth(month, clock);
        var before = store.plan(actor.clientId(), month);
        if (before.revision() != revision) throw revision();
        known(actor, items.stream().map(PlanItem::articleId).toList());
        if (!store.replacePlan(actor.clientId(), month, revision, items, actor.userId(), now())) throw revision();
        audit.changed(actor, Change.PLAN_REPLACED, actor.clientId(), revision + 1);
        return store.plan(actor.clientId(), month);
    }
    private void known(Actor actor, List<UUID> articles) {
        if (!store.articles(actor.clientId()).stream().map(Article::id).collect(Collectors.toSet()).containsAll(articles)) throw missingArticle();
    }
    private Article article(Actor actor, UUID id) {
        return store.articles(actor.clientId()).stream().filter(article -> article.id().equals(id)).findFirst().orElseThrow(BudgetCommands::missingArticle);
    }
    private <T> T change(Actor actor, Change change, Supplier<T> action) {
        try {
            access.require(actor, Permission.MANAGE);
            return tx.execute(status -> { store.provision(actor.clientId()); return action.get(); });
        } catch (BudgetProblem problem) {
            audit.refused(actor, change, problem.kind() == BudgetProblem.Kind.FORBIDDEN, problem.code());
            throw problem;
        }
    }
    private Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }
    private static BudgetProblem revision() { return BudgetProblem.conflict("REVISION_CONFLICT"); }
    private static BudgetProblem missingArticle() { return new BudgetProblem(BudgetProblem.Kind.NOT_FOUND, "ARTICLE_NOT_FOUND"); }
    private static BudgetProblem missingOperation() { return new BudgetProblem(BudgetProblem.Kind.NOT_FOUND, "OPERATION_NOT_FOUND"); }
}
