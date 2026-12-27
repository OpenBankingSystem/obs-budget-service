package ua.obs.budget.domain;

import java.util.List;
import java.util.UUID;

/** The code joins the same article of several companies; code and kind never change. */
public record Article(UUID id, String code, String name, Flow kind, boolean archived, long revision) {
    /** What a new company starts with. Taxes are recognised by the State Treasury's bank code. */
    public static final List<Article> INITIAL = List.of(expense("RENT", "Оренда"), expense("SALARY", "Зарплата"), expense("TAXES", "Податки та збори"),
            expense("SUPPLIERS", "Постачальники"), expense("SERVICES", "Послуги"), expense("MARKETING", "Реклама"), expense("BANK_FEES", "Комісії банку"),
            expense("LOANS", "Кредити"), expense("OTHER_EXPENSE", "Інші витрати"),
            new Article(null, "SALES", "Продажі", Flow.INCOME, false, 1), new Article(null, "OTHER_INCOME", "Інші надходження", Flow.INCOME, false, 1));
    public static final String TREASURY_BANK_CODE = "899998";
    private static Article expense(String code, String name) { return new Article(null, code, name, Flow.EXPENSE, false, 1); }

    public static String code(String value) {
        if (value == null || !value.matches("[A-Z][A-Z0-9_]{0,31}")) throw BudgetProblem.invalid("INVALID_ARTICLE_CODE");
        return value;
    }
    public static String name(String value) {
        if (!Texts.line(value, 140)) throw BudgetProblem.invalid("INVALID_ARTICLE_NAME");
        return value.strip();
    }
}
