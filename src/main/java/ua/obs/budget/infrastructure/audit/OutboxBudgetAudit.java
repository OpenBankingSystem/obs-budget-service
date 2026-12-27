package ua.obs.budget.infrastructure.audit;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ua.obs.audit.api.v1.*;
import ua.obs.budget.application.BudgetAudit;
import ua.obs.budget.domain.Actor;
import ua.obs.messaging.AuditOutboxStore;

@Component
class OutboxBudgetAudit implements BudgetAudit {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final AuditOutboxStore outbox;
    private final Clock clock;
    OutboxBudgetAudit(AuditOutboxStore outbox, Clock clock) { this.outbox = outbox; this.clock = clock; }

    @Override public void changed(Actor actor, Change change, UUID resourceId, long revision) {
        append(event(actor, change).setOutcome(AuditOutcome.AUDIT_OUTCOME_SUCCESS)
                .setResource(AuditResource.newBuilder().setType(change.resource()).setId(resourceId.toString()).setRevision(revision)));
    }
    @Override public void refused(Actor actor, Change change, boolean denied, String code) {
        outbox.independently(() -> append(event(actor, change).setOutcome(denied ? AuditOutcome.AUDIT_OUTCOME_DENIED : AuditOutcome.AUDIT_OUTCOME_FAILED).setReasonCode(code)));
    }

    private AuditEvent.Builder event(Actor actor, Change change) {
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var id = new UUID((now.toEpochMilli() << 16) | 0x7000L | RANDOM.nextInt(4096), (RANDOM.nextLong() & 0x3fffffffffffffffL) | 0x8000000000000000L);
        return AuditEvent.newBuilder().setSchemaVersion(1).setEventId(id.toString()).setOccurredAt(Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano()))
                .setSource("obs-budget-service").setAction("BUDGET_" + change.name()).setOperation(AuditOperation.valueOf("AUDIT_OPERATION_" + change.operation()))
                .setActor(AuditActor.newBuilder().setType(AuditActorType.AUDIT_ACTOR_TYPE_CUSTOMER_USER).setId(actor.userId().toString()).setProfileId(actor.profileId().toString()))
                .setAccess(AuditAccess.newBuilder().setChannel(AuditChannel.AUDIT_CHANNEL_WEB).setSessionId(actor.sessionId().toString())).setClientId(actor.clientId().toString());
    }
    private void append(AuditEvent.Builder event) {
        try { outbox.append(UUID.fromString(event.getEventId()), event.getClientId(), JsonFormat.printer().omittingInsignificantWhitespace().print(event)); }
        catch (InvalidProtocolBufferException failure) { throw new IllegalStateException("AUDIT_SERIALIZATION_FAILED", failure); }
    }
}
