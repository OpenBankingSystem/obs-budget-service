package ua.obs.budget.application;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import ua.obs.budget.domain.Actor;
import ua.obs.budget.domain.Company;

/** Identity from Auth and permissions from Corporate Access; nothing is cached. */
public interface CustomerAccess {
    Actor authenticate(String token);
    /** Companies where the person is an active member now. */
    List<Company> companies(Actor actor);
    /** Permission for the budget of the actor's company. */
    boolean allowed(Actor actor, Permission permission);
    /** Those of the accounts whose movements the person may see. */
    Set<UUID> readableAccounts(Actor actor, Collection<UUID> accounts);

    enum Permission {
        READ("BUDGETS_READ", "READ"), MANAGE("BUDGETS_MANAGE", "MANAGE");
        private final String feature;
        private final String action;
        Permission(String feature, String action) { this.feature = feature; this.action = action; }
        public String feature() { return feature; }
        public String action() { return action; }
    }
    default void require(Actor actor, Permission permission) {
        if (!allowed(actor, permission)) throw ua.obs.budget.domain.BudgetProblem.forbidden("ACCESS_DENIED");
    }
}
