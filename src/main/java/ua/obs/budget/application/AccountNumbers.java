package ua.obs.budget.application;

import java.util.Optional;
import java.util.UUID;

/** Account service. Throws UNAVAILABLE when it cannot answer now. */
public interface AccountNumbers {
    Optional<String> iban(UUID clientId, UUID accountId);
}
