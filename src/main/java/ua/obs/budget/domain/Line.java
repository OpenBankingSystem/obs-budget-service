package ua.obs.budget.domain;

import java.math.BigInteger;
import java.util.UUID;

/**
 * Plan and fact of one article in one currency. Without an article (code null) it holds money no rule recognised.
 * planned is null when nothing was planned; pending is null when the Payment service could not be asked.
 */
public record Line(UUID articleId, String code, String name, Flow kind, String currency, BigInteger plannedMinor, BigInteger actualMinor, BigInteger pendingMinor) {
    /** Plan minus posted and pending money; negative when the plan is exceeded. */
    public BigInteger remainingMinor() { return plannedMinor == null ? null : plannedMinor.subtract(usedMinor()); }
    /** More income than planned is not a problem. */
    public boolean over() { return kind == Flow.EXPENSE && plannedMinor != null && remainingMinor().signum() < 0; }
    BigInteger usedMinor() { return pendingMinor == null ? actualMinor : actualMinor.add(pendingMinor); }

    /** The same article of another company. */
    public Line plus(Line other) {
        return new Line(null, code, name, kind, currency, plannedMinor == null ? other.plannedMinor : other.plannedMinor == null ? plannedMinor : plannedMinor.add(other.plannedMinor),
                actualMinor.add(other.actualMinor), pendingMinor == null || other.pendingMinor == null ? null : pendingMinor.add(other.pendingMinor));
    }
}
