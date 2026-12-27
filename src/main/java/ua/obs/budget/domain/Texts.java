package ua.obs.budget.domain;

import java.util.Locale;

public final class Texts {
    private Texts() { }
    static boolean line(String value, int max) {
        return value != null && !value.isBlank() && value.strip().length() <= max && value.chars().noneMatch(Character::isISOControl);
    }
    /** What phrases of the rules are compared with. */
    public static String searchable(String counterpartyName, String purpose) {
        return ((counterpartyName == null ? "" : counterpartyName) + "\n" + (purpose == null ? "" : purpose)).toLowerCase(Locale.ROOT);
    }
    public static String currency(String value) {
        try {
            if (value != null && value.matches("[A-Z]{3}") && java.util.Currency.getInstance(value).getDefaultFractionDigits() >= 0) return value;
        } catch (IllegalArgumentException unknown) { /* reported below */ }
        throw BudgetProblem.invalid("INVALID_CURRENCY");
    }
}
