package ua.obs.budget.interfaces.scheduling;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ua.obs.budget.application.OperationIntake;

@Component
class AccountNumberJob {
    private final OperationIntake intake;
    AccountNumberJob(OperationIntake intake) { this.intake = intake; }

    @Scheduled(fixedDelayString = "${budget.accounts.interval:PT10S}", initialDelayString = "${budget.accounts.interval:PT10S}")
    void run() { intake.resolveAccounts(); }
}
