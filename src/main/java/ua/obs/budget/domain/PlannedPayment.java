package ua.obs.budget.domain;

import java.time.LocalDate;
import java.util.UUID;

/** Outgoing payment the bank has not posted. The ID is null for one that is only being typed. */
public record PlannedPayment(UUID id, LocalDate date, Long amountMinor, String currency, String counterpartyIban, String counterpartyTaxId, String counterpartyName, String purpose) { }
