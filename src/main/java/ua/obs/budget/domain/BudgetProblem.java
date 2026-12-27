package ua.obs.budget.domain;

import java.util.List;

/** Stable failure code without request content. */
public final class BudgetProblem extends RuntimeException {
    public enum Kind { INVALID, UNPROCESSABLE, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONFLICT, UNAVAILABLE }
    private final Kind kind;
    private final List<Issue> issues;
    public BudgetProblem(Kind kind, String code) { this(kind, code, List.of()); }
    private BudgetProblem(Kind kind, String code, List<Issue> issues) {
        super(code, null, false, false);
        this.kind = kind; this.issues = List.copyOf(issues);
    }
    public Kind kind() { return kind; }
    public String code() { return getMessage(); }
    public List<Issue> issues() { return issues; }

    public static BudgetProblem invalid(String code) { return new BudgetProblem(Kind.INVALID, code); }
    public static BudgetProblem conflict(String code) { return new BudgetProblem(Kind.CONFLICT, code); }
    public static BudgetProblem forbidden(String code) { return new BudgetProblem(Kind.FORBIDDEN, code); }
    public static BudgetProblem unavailable(String code) { return new BudgetProblem(Kind.UNAVAILABLE, code); }
    public static BudgetProblem rejected(List<Issue> issues) { return new BudgetProblem(Kind.UNPROCESSABLE, "BUDGET_VALIDATION_FAILED", issues); }
}
