package ua.obs.budget.domain;

/** One company of the person; the actor carries the profile they have there. */
public record Company(Actor actor, String name) { }
