package ua.obs.budget.domain;

import java.time.YearMonth;
import java.util.List;

/** Revision 0 means that nothing is planned yet. */
public record Plan(YearMonth month, long revision, List<PlanItem> items) { }
