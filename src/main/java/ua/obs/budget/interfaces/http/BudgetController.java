package ua.obs.budget.interfaces.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import ua.obs.budget.application.*;
import ua.obs.budget.domain.*;

/** Amounts are integers in currency minor units; a month is YYYY-MM. */
@RestController
@RequestMapping("/api/v1/budgets")
class BudgetController {
    record NewArticle(String code, String name, Flow kind) { }
    record ArticleChange(long expectedRevision, String name, boolean archived) { }
    record RulesReplacement(long expectedRevision, List<Rule> rules, LocalDate applyFrom) { }
    record PlanReplacement(long expectedRevision, List<PlanItem> items) { }
    record Assignment(UUID articleId) { }
    record TypedPayment(LocalDate date, Long amountMinor, String currency, String counterpartyIban, String counterpartyTaxId, String counterpartyName, String purpose) { }
    record CheckRequest(Set<UUID> paymentIds, List<TypedPayment> payments) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LineView(UUID articleId, String code, String name, Flow kind, String currency, BigInteger plannedMinor, BigInteger actualMinor, BigInteger pendingMinor, BigInteger remainingMinor, boolean over) {
        static LineView of(Line line) {
            return new LineView(line.articleId(), line.code(), line.name(), line.kind(), line.currency(), line.plannedMinor(), line.actualMinor(), line.pendingMinor(), line.remainingMinor(), line.over());
        }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ReportView(YearMonth month, List<LineView> lines, LocalDate factsFrom, boolean pendingComplete) {
        static ReportView of(Report report) { return new ReportView(report.month(), report.lines().stream().map(LineView::of).toList(), report.factsFrom(), report.pendingComplete()); }
    }
    record CompanyView(UUID companyId, String name, ReportView report) { }
    record CompaniesView(YearMonth month, List<LineView> totals, List<CompanyView> companies) { }
    private final BudgetCommands commands;
    private final BudgetQueries queries;
    BudgetController(BudgetCommands commands, BudgetQueries queries) { this.commands = commands; this.queries = queries; }

    @GetMapping("/articles") List<Article> articles(@CurrentUser Actor actor) { return queries.articles(actor); }
    @PostMapping("/articles") @ResponseStatus(HttpStatus.CREATED)
    Article create(@CurrentUser Actor actor, @RequestBody NewArticle body) { return commands.createArticle(actor, body.code(), body.name(), body.kind()); }
    @PutMapping("/articles/{id}")
    Article change(@CurrentUser Actor actor, @PathVariable UUID id, @RequestBody ArticleChange body) { return commands.changeArticle(actor, id, body.expectedRevision(), body.name(), body.archived()); }

    @GetMapping("/rules") BudgetStore.Rules rules(@CurrentUser Actor actor) { return queries.rules(actor); }
    @PutMapping("/rules")
    BudgetCommands.RulesChange replaceRules(@CurrentUser Actor actor, @RequestBody RulesReplacement body) { return commands.replaceRules(actor, body.expectedRevision(), body.rules(), body.applyFrom()); }

    @GetMapping("/plans/{month}") Plan plan(@CurrentUser Actor actor, @PathVariable YearMonth month) { return queries.plan(actor, month); }
    @PutMapping("/plans/{month}")
    Plan replacePlan(@CurrentUser Actor actor, @PathVariable YearMonth month, @RequestBody PlanReplacement body) { return commands.replacePlan(actor, month, body.expectedRevision(), body.items()); }
    @PostMapping("/plans/{month}/copy") Plan copyPlan(@CurrentUser Actor actor, @PathVariable YearMonth month, @RequestParam YearMonth from) { return commands.copyPlan(actor, from, month); }

    @GetMapping("/report") ReportView report(@CurrentUser Actor actor, @RequestParam YearMonth month) { return ReportView.of(queries.report(actor, month)); }
    @GetMapping("/companies/report")
    CompaniesView companies(@CurrentUser Actor actor, @RequestParam YearMonth month, @RequestParam(defaultValue = "") Set<UUID> companyIds) {
        var found = queries.companies(actor, month, companyIds);
        return new CompaniesView(found.month(), found.totals().stream().map(LineView::of).toList(),
                found.companies().stream().map(company -> new CompanyView(company.companyId(), company.name(), ReportView.of(company.report()))).toList());
    }
    /** Send either saved payments or typed ones. */
    @PostMapping("/check") BudgetQueries.Check check(@CurrentUser Actor actor, @RequestBody CheckRequest body) {
        return queries.check(actor, body.paymentIds() == null ? Set.of() : body.paymentIds(), body.payments() == null ? List.of() : body.payments().stream().map(BudgetController::typed).toList());
    }
    private static PlannedPayment typed(TypedPayment value) {
        if (value == null) throw BudgetProblem.invalid("INVALID_CHECK");
        return new PlannedPayment(null, value.date(), value.amountMinor(), value.currency(), value.counterpartyIban() == null ? null : value.counterpartyIban().replaceAll("\\s", "").toUpperCase(Locale.ROOT),
                value.counterpartyTaxId(), value.counterpartyName(), value.purpose());
    }

    @GetMapping("/operations")
    BudgetQueries.OperationPage operations(@CurrentUser Actor actor, @RequestParam YearMonth month, @RequestParam(required = false) UUID articleId,
            @RequestParam(defaultValue = "false") boolean withoutArticle, @RequestParam(required = false) UUID pageToken, @RequestParam(defaultValue = "50") int size) {
        return queries.operations(actor, month, withoutArticle ? Optional.empty() : articleId == null ? null : Optional.of(articleId), pageToken, size);
    }
    @PutMapping("/operations/{id}/article")
    Operation assign(@CurrentUser Actor actor, @PathVariable UUID id, @RequestBody Assignment body) {
        if (body.articleId() == null) throw BudgetProblem.invalid("ARTICLE_REQUIRED");
        return commands.assign(actor, id, body.articleId());
    }
    @DeleteMapping("/operations/{id}/article") Operation release(@CurrentUser Actor actor, @PathVariable UUID id) { return commands.assign(actor, id, null); }
}
