package ua.obs.budget.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.budget.application.AccountNumbers;
import ua.obs.budget.domain.BudgetProblem;
import ua.obs.budget.infrastructure.accountwire.AccountServiceGrpc;
import ua.obs.budget.infrastructure.accountwire.ReadAccountRequest;

@Component
class GrpcAccountNumbers implements AccountNumbers, DisposableBean {
    private final ManagedChannel channel;
    private final long deadlineMs;

    GrpcAccountNumbers(DependencyProperties config) {
        channel = Channels.open(config.account(), config.certificate(), config.privateKey(), config.ca(), 65536);
        deadlineMs = config.deadlineMs();
    }

    @Override public Optional<String> iban(UUID clientId, UUID accountId) {
        try {
            var account = AccountServiceGrpc.newBlockingStub(channel).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .readAccount(ReadAccountRequest.newBuilder().setClientId(clientId.toString()).setAccountId(accountId.toString()).build());
            var number = account.getData().getAccountNumber();
            return account.getId().equals(accountId.toString()) && account.getData().getClientId().equals(clientId.toString()) && number.matches("[A-Z0-9]{1,34}") ? Optional.of(number) : Optional.empty();
        } catch (StatusRuntimeException error) {
            if (error.getStatus().getCode() == Status.Code.NOT_FOUND) return Optional.empty();
            throw BudgetProblem.unavailable("ACCOUNT_SERVICE_UNAVAILABLE");
        }
    }
    @Override public void destroy() { channel.shutdownNow(); }
}
