package ua.obs.budget.domain;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Every filled criterion must match; the first matching rule of the list decides. */
public record Rule(UUID articleId, String iban, String bankCode, String taxId, String phrase) {
    public static final int MAXIMUM = 500;

    Rule normalized() {
        return new Rule(articleId, blank(iban) ? null : iban.replaceAll("\\s", "").toUpperCase(Locale.ROOT), blank(bankCode) ? null : bankCode.strip(),
                blank(taxId) ? null : taxId.strip(), blank(phrase) ? null : phrase.strip().toLowerCase(Locale.ROOT));
    }
    public static List<Rule> checked(List<Rule> rules) {
        if (rules == null || rules.size() > MAXIMUM || rules.stream().anyMatch(java.util.Objects::isNull)) throw BudgetProblem.invalid("INVALID_RULES");
        var result = rules.stream().map(Rule::normalized).toList();
        var issues = new java.util.ArrayList<Issue>();
        for (int i = 0; i < result.size(); i++) {
            var rule = result.get(i); var field = "rules[" + i + "]";
            if (rule.articleId == null) issues.add(Issue.error(field + ".articleId", "REQUIRED"));
            if (rule.iban == null && rule.bankCode == null && rule.taxId == null && rule.phrase == null) issues.add(Issue.error(field, "CRITERION_REQUIRED"));
            if (rule.iban != null && !rule.iban.matches("[A-Z0-9]{5,34}")) issues.add(Issue.error(field + ".iban", "INVALID"));
            if (rule.bankCode != null && !rule.bankCode.matches("[0-9]{6}")) issues.add(Issue.error(field + ".bankCode", "INVALID"));
            if (rule.taxId != null && !rule.taxId.matches("[A-Za-z0-9]{1,20}")) issues.add(Issue.error(field + ".taxId", "INVALID"));
            // Two letters would match almost every purpose.
            if (rule.phrase != null && (rule.phrase.length() < 3 || !Texts.line(rule.phrase, 140))) issues.add(Issue.error(field + ".phrase", "INVALID"));
        }
        if (!issues.isEmpty()) throw BudgetProblem.rejected(issues);
        return result;
    }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
