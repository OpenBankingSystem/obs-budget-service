package ua.obs.budget.domain;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * factsFrom is the first posted day known here; an earlier fact is missing, not zero. pendingComplete is false when the
 * Payment service was unavailable or had more payments than it returns.
 */
public record Report(YearMonth month, List<Line> lines, LocalDate factsFrom, boolean pendingComplete) { }
