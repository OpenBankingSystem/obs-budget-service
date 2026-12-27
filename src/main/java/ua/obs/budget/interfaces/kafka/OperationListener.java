package ua.obs.budget.interfaces.kafka;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ua.obs.budget.application.OperationIntake;
import ua.obs.budget.domain.BudgetProblem;
import ua.obs.budget.domain.Flow;
import ua.obs.budget.domain.Operation;
import ua.obs.budget.domain.Texts;
import ua.obs.budget.interfaces.kafka.wire.AccountOperationEvent;

/** The offset is committed after the batch is stored; a repeated operation changes nothing. */
@Component
class OperationListener {
    private static final Logger LOG = LoggerFactory.getLogger(OperationListener.class);
    private static final ZoneId KYIV = ZoneId.of("Europe/Kyiv");
    private final JsonFormat.Parser parser = JsonFormat.parser().ignoringUnknownFields();
    private final OperationIntake intake;
    OperationListener(OperationIntake intake) { this.intake = intake; }

    @KafkaListener(id = "budget-operations", topics = "${budget.operations.topic}", groupId = "${spring.kafka.consumer.group-id}", autoStartup = "${budget.operations.enabled}")
    void receive(List<ConsumerRecord<String, byte[]>> records) {
        var operations = new ArrayList<Operation>();
        for (var record : records) {
            // The statement service keeps broken records in its quarantine; here one is only skipped, never retried forever.
            try { operations.add(operation(record.value())); }
            catch (InvalidProtocolBufferException | IllegalArgumentException | DateTimeException | BudgetProblem invalid) {
                LOG.error("Operation event {}-{}@{} is skipped: {}", record.topic(), record.partition(), record.offset(), invalid.getClass().getSimpleName());
            }
        }
        intake.append(operations);
    }

    private Operation operation(byte[] value) throws InvalidProtocolBufferException {
        var event = AccountOperationEvent.newBuilder();
        if (value == null) throw new IllegalArgumentException("EMPTY_RECORD");
        parser.merge(new String(value, StandardCharsets.UTF_8), event);
        if (event.getSchemaVersion() != 1 || event.getAmountMinor() < 1 || !event.hasOccurredAt()) throw new IllegalArgumentException("INVALID_EVENT");
        var kind = switch (event.getDirection()) {
            case POSTED_DIRECTION_INCOMING -> Flow.INCOME;
            case POSTED_DIRECTION_OUTGOING -> Flow.EXPENSE;
            default -> throw new IllegalArgumentException("INVALID_DIRECTION");
        };
        var day = event.hasBookingDate() ? LocalDate.parse(event.getBookingDate()) : LocalDate.ofInstant(Instant.ofEpochSecond(event.getOccurredAt().getSeconds()), KYIV);
        return new Operation(UUID.fromString(event.getOperationId()), UUID.fromString(event.getClientId()), UUID.fromString(event.getAccountId()), kind, event.getAmountMinor(), Texts.currency(event.getCurrency()), day,
                event.hasCounterpartyIban() ? text(event.getCounterpartyIban(), 34) : null, event.hasCounterpartyName() ? text(event.getCounterpartyName(), 255) : null,
                event.hasCounterpartyTaxId() ? text(event.getCounterpartyTaxId(), 20) : null, event.hasPurpose() ? text(event.getPurpose(), 2048) : null, null, false);
    }
    private static String text(String value, int max) {
        if (value.length() > max || value.indexOf('\0') >= 0) throw new IllegalArgumentException("INVALID_TEXT");
        return value.isBlank() ? null : value;
    }
}
