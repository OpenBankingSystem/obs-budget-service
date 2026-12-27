package ua.obs.budget.domain;

import java.time.LocalDate;
import java.util.UUID;

/** Movement the bank posted. */
public record Operation(UUID id, UUID clientId, UUID accountId, Flow kind, long amountMinor, String currency, LocalDate bookingDate,
        String counterpartyIban, String counterpartyName, String counterpartyTaxId, String purpose, UUID articleId, boolean manual) { }
