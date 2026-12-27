package ua.obs.budget.domain;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Planned amount of one article in one currency for a month, in minor units. */
public record PlanItem(UUID articleId, String currency, long amountMinor) {
    private static final long MAXIMUM = 1_000_000_000_000_000L;

    public static List<PlanItem> checked(List<PlanItem> items) {
        if (items == null || items.size() > 1000 || items.stream().anyMatch(java.util.Objects::isNull)) throw BudgetProblem.invalid("INVALID_PLAN");
        var keys = new HashSet<List<Object>>();
        for (var item : items) {
            if (item.articleId == null || item.amountMinor < 1 || item.amountMinor > MAXIMUM) throw BudgetProblem.invalid("INVALID_PLAN");
            Texts.currency(item.currency);
            if (!keys.add(List.of(item.articleId, item.currency))) throw BudgetProblem.invalid("DUPLICATE_PLAN_ITEM");
        }
        return List.copyOf(items);
    }
}
