package ua.obs.budget.infrastructure.clients;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import java.io.File;
import java.util.UUID;
import ua.obs.budget.domain.BudgetProblem;

/** mTLS channels and the parts common to every client. */
final class Channels {
    private Channels() { }

    static ManagedChannel open(String address, String certificate, String privateKey, String ca, int maxMessageSize) {
        try {
            var tls = GrpcSslContexts.forClient().trustManager(new File(ca)).keyManager(new File(certificate), new File(privateKey)).build();
            return NettyChannelBuilder.forTarget(address).sslContext(tls).maxInboundMessageSize(maxMessageSize).disableRetry().build();
        } catch (Exception invalid) { throw new IllegalStateException("Invalid mTLS configuration of a budget dependency", invalid); }
    }
    /** Null unless the text is a canonical UUIDv7. */
    static UUID identifier(String value) {
        try {
            var id = UUID.fromString(value);
            return id.version() == 7 && id.variant() == 2 && id.toString().equals(value) ? id : null;
        } catch (IllegalArgumentException malformed) { return null; }
    }
    static BudgetProblem failure(StatusRuntimeException error, String denied, String unavailable) {
        return switch (error.getStatus().getCode()) {
            case UNAUTHENTICATED -> new BudgetProblem(BudgetProblem.Kind.UNAUTHENTICATED, "INVALID_ACCESS_TOKEN");
            case PERMISSION_DENIED, NOT_FOUND -> BudgetProblem.forbidden(denied);
            default -> BudgetProblem.unavailable(unavailable);
        };
    }
}
