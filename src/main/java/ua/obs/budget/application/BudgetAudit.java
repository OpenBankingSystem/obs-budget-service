package ua.obs.budget.application;

import java.util.UUID;
import ua.obs.budget.domain.Actor;

/** Port to the central audit; amounts, accounts and purposes are never passed. */
public interface BudgetAudit {
    enum Change {
        ARTICLE_CREATED("CREATE", "BUDGET_ARTICLE"), ARTICLE_CHANGED("UPDATE", "BUDGET_ARTICLE"), RULES_REPLACED("UPDATE", "BUDGET_RULES"),
        PLAN_REPLACED("UPDATE", "BUDGET_PLAN"), OPERATION_ASSIGNED("UPDATE", "BUDGET_OPERATION");
        private final String operation;
        private final String resource;
        Change(String operation, String resource) { this.operation = operation; this.resource = resource; }
        public String operation() { return operation; }
        public String resource() { return resource; }
    }
    /** Joins the caller's transaction. */
    void changed(Actor actor, Change change, UUID resourceId, long revision);
    /** A refused attempt, kept in its own transaction. */
    void refused(Actor actor, Change change, boolean denied, String code);
}
