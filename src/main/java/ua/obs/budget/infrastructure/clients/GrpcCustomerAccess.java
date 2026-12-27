package ua.obs.budget.infrastructure.clients;

import io.grpc.Context;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import ua.obs.budget.application.CustomerAccess;
import ua.obs.budget.domain.Actor;
import ua.obs.budget.domain.BudgetProblem;
import ua.obs.budget.domain.Company;
import ua.obs.budget.infrastructure.accesswire.*;
import ua.obs.budget.infrastructure.authwire.AccessContextServiceGrpc;
import ua.obs.budget.infrastructure.authwire.ResolveAccessContextRequest;

@Component
class GrpcCustomerAccess implements CustomerAccess, DisposableBean {
    private static final int MAX_COMPANIES = 200;
    private static final int PARALLEL_CHECKS = 16;
    private final ManagedChannel auth;
    private final ManagedChannel access;
    private final long deadlineMs;

    GrpcCustomerAccess(DependencyProperties config) {
        auth = Channels.open(config.auth(), config.certificate(), config.privateKey(), config.ca(), 16384);
        access = Channels.open(config.access(), config.certificate(), config.privateKey(), config.ca(), 131072);
        deadlineMs = config.deadlineMs();
    }

    @Override public Actor authenticate(String token) {
        try {
            var context = AccessContextServiceGrpc.newBlockingStub(auth).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                    .resolveAccessContext(ResolveAccessContextRequest.newBuilder().setAccessToken(token).setExpectedAudience("obs-corporate-api").build());
            return actor(context.getUserId(), context.getProfileId(), context.getLegalEntityId(), Channels.identifier(context.getSessionId()), token);
        } catch (StatusRuntimeException error) {
            if (error.getStatus().getCode() == Status.Code.UNAUTHENTICATED) throw new BudgetProblem(BudgetProblem.Kind.UNAUTHENTICATED, "INVALID_ACCESS_TOKEN");
            throw BudgetProblem.unavailable("AUTHENTICATION_UNAVAILABLE");
        }
    }
    @Override public List<Company> companies(Actor actor) {
        try {
            var result = new ArrayList<Company>(); var token = "";
            do {
                // A partial report would look complete.
                if (result.size() >= MAX_COMPANIES) throw BudgetProblem.invalid("TOO_MANY_COMPANIES");
                var page = client().listAccessibleProfiles(ListAccessibleProfilesRequest.newBuilder().setUserId(actor.userId().toString()).setPageSize(50).setPageToken(token).build());
                for (var profile : page.getProfilesList()) result.add(new Company(actor(actor.userId().toString(), profile.getProfileId(), profile.getLegalEntityId(), actor.sessionId(), actor.token()),
                        profile.getLegalEntityDisplayName()));
                token = page.getNextPageToken();
            } while (!token.isEmpty());
            return result;
        } catch (StatusRuntimeException error) { throw unavailable(); }
    }
    @Override public boolean allowed(Actor actor, Permission permission) {
        try {
            var profile = client().resolveProfileAccess(ResolveProfileAccessRequest.newBuilder().setUserId(actor.userId().toString()).setProfileId(actor.profileId().toString()).build());
            return profile.getAllowed() && actor.userId().toString().equals(profile.getUserId()) && actor.profileId().toString().equals(profile.getProfileId())
                    && actor.clientId().toString().equals(profile.getLegalEntityId()) && check(actor, permission.feature(), permission.action(), "BUDGET", actor.clientId());
        } catch (StatusRuntimeException error) { throw unavailable(); }
    }
    @Override public Set<UUID> readableAccounts(Actor actor, Collection<UUID> accounts) {
        var permits = new Semaphore(PARALLEL_CHECKS); var context = Context.current();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var checks = new HashMap<UUID, Future<Boolean>>();
            for (var id : accounts) checks.put(id, workers.submit(context.wrap(() -> {
                permits.acquire();
                try { return check(actor, "ACCOUNTS_READ", "READ", "ACCOUNT", id); } finally { permits.release(); }
            })));
            var readable = new HashSet<UUID>();
            for (var check : checks.entrySet()) if (check.getValue().get()) readable.add(check.getKey());
            return readable;
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch (ExecutionException failure) { throw unavailable(); }
    }

    private boolean check(Actor actor, String feature, String action, String type, UUID resource) {
        return client().checkProfilePermission(CheckProfilePermissionRequest.newBuilder().setUserId(actor.userId().toString()).setProfileId(actor.profileId().toString())
                .setLegalEntityId(actor.clientId().toString()).setFeatureCode(feature).setAction(action).setResourceType(type).setResourceId(resource.toString()).build()).getAllowed();
    }
    private static Actor actor(String user, String profile, String client, UUID session, String token) {
        var actor = new Actor(Channels.identifier(user), Channels.identifier(profile), Channels.identifier(client), session, token);
        if (actor.userId() == null || actor.profileId() == null || actor.clientId() == null || session == null) throw BudgetProblem.unavailable("INVALID_ACCESS_CONTEXT");
        return actor;
    }
    private CorporateProfileAccessServiceGrpc.CorporateProfileAccessServiceBlockingStub client() { return CorporateProfileAccessServiceGrpc.newBlockingStub(access).withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS); }
    private static BudgetProblem unavailable() { return BudgetProblem.unavailable("ACCESS_SERVICE_UNAVAILABLE"); }
    @Override public void destroy() { auth.shutdownNow(); access.shutdownNow(); }
}
