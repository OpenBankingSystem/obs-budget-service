package ua.obs.budget.application;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import ua.obs.budget.domain.BudgetProblem;
import ua.obs.budget.domain.Operation;

/** Facts from the bank. Account numbers are looked up later, so an outage of the Account service never stops the facts. */
@Service
public class OperationIntake {
    private static final Logger LOG = LoggerFactory.getLogger(OperationIntake.class);
    private static final int ACCOUNTS_PER_RUN = 50;
    private final BudgetStore store;
    private final AccountNumbers numbers;
    private final TransactionOperations tx;
    private final Clock clock;

    public OperationIntake(BudgetStore store, AccountNumbers numbers, TransactionOperations tx, Clock clock) {
        this.store = store; this.numbers = numbers; this.tx = tx; this.clock = clock;
    }

    public void append(List<Operation> operations) {
        if (!operations.isEmpty()) tx.executeWithoutResult(status -> store.append(operations));
    }

    /** Until an account has its number, transfers to it look like ordinary expenses. */
    public void resolveAccounts() {
        for (var account : tx.execute(status -> store.unknownAccounts(clock.instant(), ACCOUNTS_PER_RUN))) {
            try {
                var iban = numbers.iban(account.clientId(), account.accountId());
                tx.executeWithoutResult(status -> {
                    if (iban.isPresent()) store.numbered(account.accountId(), iban.get());
                    else store.retryAccount(account.accountId(), clock.instant().plus(Duration.ofHours(1)));
                });
            } catch (BudgetProblem unavailable) {
                LOG.warn("Account numbers are not resolved yet: {}", unavailable.code());
                return;
            }
        }
    }
}
