package ua.obs.budget.infrastructure.clients;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("budget.dependencies")
public record DependencyProperties(String auth, String access, String account, String payment, String certificate, String privateKey, String ca, @DefaultValue("3000") long deadlineMs) {
    public DependencyProperties {
        for (var value : new String[] {auth, access, account, payment, certificate, privateKey, ca})
            if (value == null || value.isBlank()) throw new IllegalArgumentException("Every budget.dependencies address and TLS file is required");
        if (deadlineMs < 100 || deadlineMs > 30_000) throw new IllegalArgumentException("budget.dependencies.deadline-ms must be 100..30000");
    }
}
