package ua.obs.budget.application;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import ua.obs.budget.domain.PlannedPayment;

/** Payment service. The caller has already checked the person's rights in this company. */
public interface OutgoingPayments {
    record Found(List<PlannedPayment> payments, boolean complete) { }
    /** Signed, but not posted by the bank yet. Throws UNAVAILABLE. */
    Found unposted(UUID clientId);
    /** The named payments in any state; unknown ones and transfers between own accounts are absent. */
    List<PlannedPayment> named(UUID clientId, Set<UUID> ids);
}
