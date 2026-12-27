package ua.obs.budget.domain;

/** Kind of an article and, for posted money, its direction. */
public enum Flow {
    INCOME("INCOMING"), EXPENSE("OUTGOING");
    private final String direction;
    Flow(String direction) { this.direction = direction; }
    public String direction() { return direction; }
    public static Flow of(String direction) { return "INCOMING".equals(direction) ? INCOME : EXPENSE; }
}
