package ua.obs.budget.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.budget.application.OutgoingPayments;
import ua.obs.budget.domain.BudgetProblem;
import ua.obs.budget.domain.PlannedPayment;
import ua.obs.budget.infrastructure.paymentwire.*;

@Component
class GrpcOutgoingPayments implements OutgoingPayments, DisposableBean {
    private final ManagedChannel channel;
    private final long deadlineMs;

    GrpcOutgoingPayments(DependencyProperties config) {
        channel = Channels.open(config.payment(), config.certificate(), config.privateKey(), config.ca(), 8 * 1024 * 1024);
        deadlineMs = config.deadlineMs();
    }

    @Override public Found unposted(UUID clientId) {
        var response = list(ListBudgetPaymentsRequest.newBuilder().setClientId(clientId.toString()).build());
        return new Found(payments(response), !response.getTruncated());
    }
    @Override public List<PlannedPayment> named(UUID clientId, Set<UUID> ids) {
        return payments(list(ListBudgetPaymentsRequest.newBuilder().setClientId(clientId.toString()).addAllPaymentIds(ids.stream().map(UUID::toString).toList()).build()));
    }

    private BudgetPayments list(ListBudgetPaymentsRequest request) {
        try { return PaymentBudgetServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS).listBudgetPayments(request); }
        catch (StatusRuntimeException error) { throw BudgetProblem.unavailable("PAYMENT_SERVICE_UNAVAILABLE"); }
    }
    private static List<PlannedPayment> payments(BudgetPayments response) {
        try {
            return response.getPaymentsList().stream().map(value -> new PlannedPayment(UUID.fromString(value.getPaymentId()), value.hasValueDate() ? LocalDate.parse(value.getValueDate()) : null,
                    value.hasAmountMinor() ? value.getAmountMinor() : null, value.getCurrency(), text(value.getCounterpartyIban()), text(value.getCounterpartyTaxId()),
                    text(value.getCounterpartyName()), text(value.getPurpose()))).toList();
        } catch (IllegalArgumentException | DateTimeException malformed) { throw BudgetProblem.unavailable("INVALID_PAYMENT_RESPONSE"); }
    }
    private static String text(String value) { return value.isEmpty() ? null : value; }
    @Override public void destroy() { channel.shutdownNow(); }
}
