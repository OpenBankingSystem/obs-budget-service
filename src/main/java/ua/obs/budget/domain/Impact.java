package ua.obs.budget.domain;

import java.math.BigInteger;
import java.time.YearMonth;
import java.util.UUID;

/** What the checked payments do to one article. It only warns: nothing here can stop a payment. */
public record Impact(YearMonth month, UUID articleId, String articleName, String currency, int payments, BigInteger requestedMinor, BigInteger plannedMinor,
        BigInteger actualMinor, BigInteger pendingMinor, BigInteger overByMinor, Warning warning) {
    public enum Warning { NONE, OVER_BUDGET, NO_PLAN, NO_ARTICLE }

    public static Impact of(YearMonth month, Line line, int payments, BigInteger requested) {
        BigInteger over = line.plannedMinor() == null ? null : line.usedMinor().add(requested).subtract(line.plannedMinor()).max(BigInteger.ZERO);
        var warning = line.code() == null ? Warning.NO_ARTICLE : over == null ? Warning.NO_PLAN : over.signum() > 0 ? Warning.OVER_BUDGET : Warning.NONE;
        return new Impact(month, line.articleId(), line.name(), line.currency(), payments, requested, line.plannedMinor(), line.actualMinor(), line.pendingMinor(), over, warning);
    }
}
