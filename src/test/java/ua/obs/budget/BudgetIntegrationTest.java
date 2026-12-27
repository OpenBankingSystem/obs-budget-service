package ua.obs.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.budget.application.OperationIntake;
import ua.obs.budget.domain.Flow;
import ua.obs.budget.domain.Operation;
import ua.obs.budget.infrastructure.accesswire.*;
import ua.obs.budget.infrastructure.accountwire.*;
import ua.obs.budget.infrastructure.authwire.*;
import ua.obs.budget.infrastructure.paymentwire.*;
import ua.obs.budget.interfaces.kafka.wire.AccountOperationEvent;
import ua.obs.budget.interfaces.kafka.wire.PostedDirection;

/** Real PostgreSQL, Kafka, HTTP and mTLS; Auth, Access, Account and Payment are controlled stand-ins. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BudgetIntegrationTest {
    private static final String TOPIC = "obs.payment.account-operations.v1", LANDLORD = "UA213223130000026007233566001", OWN = "UA903052992990004149123456789", SISTER = "UA573543470006762462054925026";
    private static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");
    private static final KafkaContainer kafka = new KafkaContainer("apache/kafka-native:3.8.0");
    private static final TlsTestMaterial tls;
    private static final Server neighbours;
    private static final UUID USER = id(1), SESSION = id(2), FIRST = id(3), FIRST_PROFILE = id(4), SECOND = id(5), SECOND_PROFILE = id(6), ACCOUNT = id(7), HIDDEN = id(8), SISTER_ACCOUNT = id(9);
    private static final Set<String> denied = ConcurrentHashMap.newKeySet();
    private static final List<BudgetPayment> payments = new CopyOnWriteArrayList<>();
    private static volatile boolean paymentOutage, secondCompany;
    static {
        try {
            tls = new TlsTestMaterial(); postgres.start(); kafka.start();
            neighbours = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts.forServer(tls.authorized.certificate().toFile(), tls.authorized.key().toFile()).trustManager(tls.caCertificate.toFile())
                    .clientAuth(ClientAuth.REQUIRE).build()).addService(new Auth()).addService(new Access()).addService(new Accounts()).addService(new Payments()).build().start();
        } catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }
    @TestConfiguration static class Time {
        /** 23 December 2026, noon in Kyiv. */
        @Bean @Primary Clock testClock() { return Clock.fixed(Instant.parse("2026-12-23T10:00:00Z"), ZoneOffset.UTC); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl); registry.add("spring.datasource.username", postgres::getUsername); registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        registry.add("obs.audit.relay-enabled", () -> false); registry.add("budget.accounts.interval", () -> "PT1H");
        for (var name : List.of("auth", "access", "account", "payment")) registry.add("budget.dependencies." + name, () -> "localhost:" + neighbours.getPort());
        registry.add("budget.dependencies.certificate", () -> tls.authorized.certificate().toString()); registry.add("budget.dependencies.private-key", () -> tls.authorized.key().toString());
        registry.add("budget.dependencies.ca", () -> tls.caCertificate.toString());
    }
    @Autowired JdbcTemplate sql;
    @Autowired OperationIntake intake;
    @Value("${local.server.port}") int port;
    private static final HttpClient http = HttpClient.newHttpClient();
    private static final JsonMapper json = new JsonMapper();

    @BeforeEach void reset() {
        sql.execute("TRUNCATE budget.companies, budget.accounts, budget.audit_outbox CASCADE");
        denied.clear(); payments.clear(); paymentOutage = false; secondCompany = true;
    }
    @AfterAll static void close() { neighbours.shutdownNow(); kafka.stop(); postgres.stop(); http.close(); }

    @Test void comparesPlanWithPostedAndPendingMoney() throws Exception {
        var rent = article("RENT"); var taxes = article("TAXES");
        assertThat(get("/articles").size()).isEqualTo(11);
        rules(0, List.of(Map.of("articleId", rent, "iban", "UA21 3223 1300 0002 6007 2335 6600 1"), Map.of("articleId", taxes, "bankCode", "899998"), Map.of("articleId", article("SERVICES"), "phrase", "Хостинг")));
        plan("2026-12", 0, Map.of("articleId", rent, "currency", "UAH", "amountMinor", 100_000), Map.of("articleId", article("SALES"), "currency", "UAH", "amountMinor", 1_000_000));
        var hosting = operation(ACCOUNT, Flow.EXPENSE, 500, "2026-12-05", "UA083052992990004149123456788", "Оплата за ХОСТИНГ");
        intake.append(List.of(operation(ACCOUNT, Flow.EXPENSE, 60_000, "2026-12-01", LANDLORD, "Оренда"), hosting, operation(ACCOUNT, Flow.EXPENSE, 7_000, "2026-12-02", "UA538999980000355139201001026", "ЄП"),
                operation(ACCOUNT, Flow.INCOME, 5_000, "2026-12-03", LANDLORD, "Повернення"), operation(ACCOUNT, Flow.EXPENSE, 1, "2026-11-30", LANDLORD, "Листопад")));
        intake.append(List.of(hosting));
        payments.add(payment(id(50), 30_000, LANDLORD, "2026-12-01")); payments.add(payment(id(51), 9_000, LANDLORD, "2027-01-10"));
        var report = get("/report?month=2026-12");
        var line = line(report, "RENT");
        assertThat(line.path("actualMinor").longValue()).isEqualTo(60_000); assertThat(line.path("pendingMinor").longValue()).isEqualTo(30_000);
        assertThat(line.path("remainingMinor").longValue()).isEqualTo(10_000); assertThat(line.path("over").booleanValue()).isFalse();
        assertThat(line(report, "TAXES").path("actualMinor").longValue()).isEqualTo(7_000); assertThat(line(report, "TAXES").path("remainingMinor").isMissingNode()).isTrue();
        assertThat(line(report, "SERVICES").path("actualMinor").longValue()).as("a repeated event is one operation").isEqualTo(500);
        assertThat(line(report, "SALES").path("over").booleanValue()).isFalse();
        assertThat(line(report, null).path("kind").stringValue()).as("an expense rule never takes income").isEqualTo("INCOME");
        assertThat(report.path("factsFrom").stringValue()).isEqualTo("2026-11-30");
        assertThat(line(get("/report?month=2027-01"), "RENT").path("pendingMinor").longValue()).isEqualTo(9_000);
        assertThat(line(get("/report?month=2026-11"), "RENT").path("pendingMinor").longValue()).isZero();

        paymentOutage = true;
        var partial = get("/report?month=2026-12");
        assertThat(partial.path("pendingComplete").booleanValue()).isFalse(); assertThat(line(partial, "RENT").path("pendingMinor").isMissingNode()).isTrue();
        assertThat(line(partial, "RENT").path("actualMinor").longValue()).isEqualTo(60_000);
    }

    @Test void warnsButNeverCountsASignedPaymentTwice() throws Exception {
        var rent = article("RENT"); rules(0, List.of(Map.of("articleId", rent, "iban", LANDLORD)));
        plan("2026-12", 0, Map.of("articleId", rent, "currency", "UAH", "amountMinor", 100_000));
        payments.add(payment(id(50), 70_000, LANDLORD, "2026-12-23"));
        var signed = ok(send("POST", "/check", Map.of("paymentIds", List.of(id(50)))), 200);
        assertThat(signed.path("impacts").get(0).path("warning").stringValue()).isEqualTo("NONE"); assertThat(signed.path("impacts").get(0).path("pendingMinor").longValue()).isZero();
        var typed = ok(send("POST", "/check", Map.of("payments", List.of(typed(20_000, LANDLORD), typed(22_000, LANDLORD), typed(10, "UA083052992990004149123456788")))), 200);
        assertThat(typed.path("impacts").size()).isEqualTo(2);
        var over = typed.path("impacts").valueStream().filter(row -> row.path("articleName").isString()).findFirst().orElseThrow();
        assertThat(over.path("warning").stringValue()).isEqualTo("OVER_BUDGET"); assertThat(over.path("overByMinor").longValue()).isEqualTo(12_000); assertThat(over.path("payments").intValue()).isEqualTo(2);
        assertThat(typed.path("impacts").toString()).contains("NO_ARTICLE");
        assertThat(ok(send("POST", "/check", Map.of("paymentIds", List.of(id(50), id(99)))), 200).path("skipped").intValue()).isEqualTo(1);
        var other = new HashMap<>(typed(5, LANDLORD)); other.put("currency", "USD");
        assertThat(ok(send("POST", "/check", Map.of("payments", List.of(other))), 200).path("impacts").get(0).path("warning").stringValue()).isEqualTo("NO_PLAN");
        assertThat(error(send("POST", "/check", Map.of()))).isEqualTo("400 INVALID_CHECK");
        paymentOutage = true;
        assertThat(error(send("POST", "/check", Map.of("paymentIds", List.of(id(50)))))).isEqualTo("503 PAYMENT_SERVICE_UNAVAILABLE");
        assertThat(ok(send("POST", "/check", Map.of("payments", List.of(typed(200_000, LANDLORD)))), 200).path("impacts").get(0).path("overByMinor").longValue()).as("posted money alone is enough to warn").isEqualTo(100_000);
    }

    @Test void transfersBetweenOwnAccountsAndCompaniesAreNotMoneySpent() throws Exception {
        intake.append(List.of(operation(ACCOUNT, Flow.EXPENSE, 1_000, "2026-12-01", OWN, "Між своїми"), operation(HIDDEN, Flow.INCOME, 1_000, "2026-12-01", OWN, "Між своїми"),
                operation(ACCOUNT, Flow.EXPENSE, 400, "2026-12-02", SISTER, "Позика групі"), operation(SECOND, SISTER_ACCOUNT, Flow.INCOME, 400, "2026-12-02", OWN, "Позика групі"),
                operation(SECOND, SISTER_ACCOUNT, Flow.EXPENSE, 50, "2026-12-02", LANDLORD, "Оренда")));
        assertThat(get("/report?month=2026-12").path("lines").valueStream().map(row -> row.path("actualMinor").longValue())).as("income and expense before the account number is known").containsExactly(1_000L, 1_400L);
        intake.resolveAccounts();
        var alone = get("/report?month=2026-12");
        assertThat(alone.path("lines").size()).isEqualTo(1); assertThat(line(alone, null).path("actualMinor").longValue()).as("another company's account is outside this one").isEqualTo(400);
        var group = get("/companies/report?month=2026-12");
        assertThat(group.path("companies").size()).isEqualTo(2);
        assertThat(group.path("totals").size()).isEqualTo(1); assertThat(group.path("totals").get(0).path("actualMinor").longValue()).isEqualTo(50);
        assertThat(get("/companies/report?month=2026-12&companyIds=" + FIRST).path("totals").get(0).path("actualMinor").longValue()).isEqualTo(400);
        denied.add(SECOND + ":BUDGETS_READ");
        assertThat(get("/companies/report?month=2026-12").path("companies").size()).isEqualTo(1);
        secondCompany = false;
        assertThat(error(send("GET", "/companies/report?month=2026-12&companyIds=" + SECOND, null))).isEqualTo("403 ACCESS_DENIED");
    }

    @Test void handAssignmentSurvivesNewRulesAndHiddenAccountsStayHidden() throws Exception {
        var rent = article("RENT"); var services = article("SERVICES");
        var one = operation(ACCOUNT, Flow.EXPENSE, 10, "2026-12-01", LANDLORD, "Оренда"); var two = operation(ACCOUNT, Flow.EXPENSE, 20, "2026-12-02", LANDLORD, "Оренда");
        var old = operation(ACCOUNT, Flow.EXPENSE, 30, "2026-11-02", LANDLORD, "Оренда"); var secret = operation(HIDDEN, Flow.EXPENSE, 40, "2026-12-03", LANDLORD, "Премія");
        intake.append(List.of(one, two, old, secret));
        denied.add("ACCOUNT:" + HIDDEN);
        ok(send("PUT", "/operations/" + one.id() + "/article", Map.of("articleId", services)), 200);
        assertThat(rules(0, List.of(Map.of("articleId", rent, "taxId", "12345678"))).path("changedOperations").intValue()).as("only this month and not the one set by hand").isEqualTo(2);
        var page = get("/operations?month=2026-12&size=1");
        assertThat(page.path("hiddenAccounts").intValue()).isEqualTo(1); assertThat(page.path("operations").get(0).path("id").stringValue()).isEqualTo(two.id().toString());
        var rest = get("/operations?month=2026-12&size=1&pageToken=" + page.path("next").stringValue());
        assertThat(rest.path("operations").get(0).path("articleId").stringValue()).isEqualTo(services); assertThat(rest.path("next").isNull()).isTrue();
        assertThat(get("/operations?month=2026-12").toString()).doesNotContain("Премія");
        assertThat(line(get("/report?month=2026-12"), "RENT").path("actualMinor").longValue()).as("totals cover every account").isEqualTo(60);
        assertThat(get("/operations?month=2026-11&withoutArticle=true").path("operations").size()).isEqualTo(1);
        assertThat(rules(1, List.of(Map.of("articleId", rent, "iban", LANDLORD)), "2026-11-01").path("changedOperations").intValue()).isEqualTo(1);
        ok(send("DELETE", "/operations/" + one.id() + "/article", null), 200);
        assertThat(get("/operations?month=2026-12&articleId=" + rent).path("operations").size()).isEqualTo(2);
        assertThat(error(send("PUT", "/operations/" + secret.id() + "/article", Map.of("articleId", rent)))).isEqualTo("404 OPERATION_NOT_FOUND");
        assertThat(error(send("PUT", "/operations/" + one.id() + "/article", Map.of("articleId", article("SALES"))))).isEqualTo("409 ARTICLE_KIND_MISMATCH");
        var audit = sql.queryForList("SELECT payload FROM budget.audit_outbox", String.class);
        assertThat(audit).anyMatch(event -> event.contains("BUDGET_RULES_REPLACED")).noneMatch(event -> event.contains(LANDLORD) || event.contains("Оренда"));
    }

    @Test void protectsArticlesPlansAndRights() throws Exception {
        assertThat(error(send("POST", "/articles", Map.of("code", "RENT", "name", "Ще оренда", "kind", "EXPENSE")))).isEqualTo("409 ARTICLE_CODE_USED");
        var made = ok(send("POST", "/articles", Map.of("code", "TRAVEL", "name", "Відрядження", "kind", "EXPENSE")), 201); var id = made.path("id").stringValue();
        plan("2026-12", 0, Map.of("articleId", id, "currency", "UAH", "amountMinor", 5), Map.of("articleId", article("RENT"), "currency", "UAH", "amountMinor", 7));
        assertThat(error(send("PUT", "/plans/2026-12", Map.of("expectedRevision", 0, "items", List.of())))).isEqualTo("409 REVISION_CONFLICT");
        assertThat(ok(send("PUT", "/articles/" + id, Map.of("expectedRevision", 1, "name", "Відрядження", "archived", true)), 200).path("revision").intValue()).isEqualTo(2);
        var copied = ok(send("POST", "/plans/2027-01/copy?from=2026-12", null), 200);
        assertThat(copied.path("items").size()).as("an archived article is not planned again").isEqualTo(1);
        assertThat(error(send("POST", "/plans/2027-01/copy?from=2026-12", null))).isEqualTo("409 PLAN_NOT_EMPTY");
        assertThat(error(send("PUT", "/plans/2026-12", Map.of("expectedRevision", 1, "items", List.of(Map.of("articleId", id(77), "currency", "UAH", "amountMinor", 1)))))).isEqualTo("404 ARTICLE_NOT_FOUND");
        assertThat(error(send("GET", "/report?month=1990-01", null))).isEqualTo("400 INVALID_MONTH");
        assertThat(send("PUT", "/rules", Map.of("expectedRevision", 0, "rules", List.of(Map.of("articleId", id, "phrase", "аб")))).statusCode()).isEqualTo(422);
        denied.add(FIRST + ":BUDGETS_MANAGE");
        assertThat(error(send("POST", "/articles", Map.of("code", "X", "name", "X", "kind", "EXPENSE")))).isEqualTo("403 ACCESS_DENIED"); assertThat(get("/articles").size()).isEqualTo(12);
        var refused = sql.queryForList("SELECT payload FROM budget.audit_outbox", String.class);
        assertThat(refused).filteredOn(event -> event.contains("AUDIT_OUTCOME_DENIED")).singleElement().satisfies(event -> assertThat(event).contains("BUDGET_ARTICLE_CREATED", "ACCESS_DENIED"));
        assertThat(refused).anyMatch(event -> event.contains("AUDIT_OUTCOME_FAILED") && event.contains("REVISION_CONFLICT"));
        denied.add(FIRST + ":BUDGETS_READ");
        assertThat(error(send("GET", "/report?month=2026-12", null))).isEqualTo("403 ACCESS_DENIED");
        assertThat(sql.queryForObject("SELECT count(*) FROM budget.audit_outbox", Integer.class)).as("reading is not audited, as in the other services").isEqualTo(refused.size());
        assertThat(http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/budgets/articles")).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
    }

    @Test void readsBankOperationsFromKafkaAndSkipsBrokenOnes() throws Exception {
        try (var producer = new KafkaProducer<String, byte[]>(Map.of("bootstrap.servers", kafka.getBootstrapServers()), new StringSerializer(), new ByteArraySerializer())) {
            var event = AccountOperationEvent.newBuilder().setSchemaVersion(1).setEventId(id(60).toString()).setOperationId(UUID.randomUUID().toString()).setClientId(FIRST.toString()).setAccountId(ACCOUNT.toString())
                    .setBankOperationId("B1").setDirection(PostedDirection.POSTED_DIRECTION_OUTGOING).setAmountMinor(321).setCurrency("UAH").setOccurredAt(Timestamp.newBuilder().setSeconds(Instant.parse("2026-12-04T22:30:00Z").getEpochSecond()))
                    .setCounterpartyIban("UA538999980000355139201001026").setPurpose("Податок");
            producer.send(new ProducerRecord<>(TOPIC, ACCOUNT.toString(), "{broken".getBytes(StandardCharsets.UTF_8))).get();
            producer.send(new ProducerRecord<>(TOPIC, ACCOUNT.toString(), JsonFormat.printer().print(event).getBytes(StandardCharsets.UTF_8))).get();
        }
        await().atMost(Duration.ofSeconds(40)).until(() -> sql.queryForObject("SELECT count(*) FROM budget.operations", Integer.class) == 1);
        assertThat(sql.queryForObject("SELECT booking_date::text FROM budget.operations", String.class)).as("the day in Kyiv").isEqualTo("2026-12-05");
        assertThat(line(get("/report?month=2026-12"), "TAXES").path("actualMinor").longValue()).as("a new company already recognises the treasury").isEqualTo(321);
    }

    private static Operation operation(UUID account, Flow kind, long amount, String day, String iban, String purpose) { return operation(FIRST, account, kind, amount, day, iban, purpose); }
    private static Operation operation(UUID client, UUID account, Flow kind, long amount, String day, String iban, String purpose) {
        return new Operation(UUID.randomUUID(), client, account, kind, amount, "UAH", LocalDate.parse(day), iban, "Контрагент", "12345678", purpose, null, false);
    }
    private static BudgetPayment payment(UUID id, long amount, String iban, String day) {
        return BudgetPayment.newBuilder().setPaymentId(id.toString()).setState(PaymentState.PAYMENT_STATE_QUEUED).setAmountMinor(amount).setCurrency("UAH").setCounterpartyIban(iban).setValueDate(day).setPurpose("Оренда").build();
    }
    private static Map<String, Object> typed(long amount, String iban) { return Map.of("amountMinor", amount, "currency", "UAH", "counterpartyIban", iban, "purpose", "Рахунок", "date", "2026-12-25"); }
    private String article(String code) throws Exception { return get("/articles").valueStream().filter(row -> row.path("code").stringValue().equals(code)).findFirst().orElseThrow().path("id").stringValue(); }
    private JsonNode rules(long revision, List<?> rules) throws Exception { return ok(send("PUT", "/rules", Map.of("expectedRevision", revision, "rules", rules)), 200); }
    private JsonNode rules(long revision, List<?> rules, String from) throws Exception { return ok(send("PUT", "/rules", Map.of("expectedRevision", revision, "rules", rules, "applyFrom", from)), 200); }
    private void plan(String month, long revision, Map<?, ?>... items) throws Exception { ok(send("PUT", "/plans/" + month, Map.of("expectedRevision", revision, "items", List.of(items))), 200); }
    private static JsonNode line(JsonNode report, String code) {
        return report.path("lines").valueStream().filter(row -> code == null ? row.path("code").isMissingNode() : code.equals(row.path("code").stringValue(""))).findFirst().orElseThrow(() -> new AssertionError(report.toString()));
    }
    private JsonNode get(String path) throws Exception { return ok(send("GET", path, null), 200); }
    private HttpResponse<String> send(String method, String path, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/budgets" + path)).header("Authorization", "Bearer owner").header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build(), HttpResponse.BodyHandlers.ofString());
    }
    private static JsonNode ok(HttpResponse<String> response, int status) { assertThat(response.statusCode()).as(response.body()).isEqualTo(status); return json.readTree(response.body()); }
    private static String error(HttpResponse<String> response) { return response.statusCode() + " " + json.readTree(response.body()).path("code").stringValue(); }
    private static UUID id(int n) { return UUID.fromString("019d0100-0000-7000-8000-" + String.format("%012d", n)); }
    private static <T> void answer(StreamObserver<T> observer, T value) { observer.onNext(value); observer.onCompleted(); }

    private static final class Auth extends AccessContextServiceGrpc.AccessContextServiceImplBase {
        @Override public void resolveAccessContext(ResolveAccessContextRequest request, StreamObserver<ResolveAccessContextResponse> observer) {
            answer(observer, ResolveAccessContextResponse.newBuilder().setUserId(USER.toString()).setProfileId(FIRST_PROFILE.toString()).setLegalEntityId(FIRST.toString()).setSessionId(SESSION.toString()).build());
        }
    }
    private static final class Access extends CorporateProfileAccessServiceGrpc.CorporateProfileAccessServiceImplBase {
        @Override public void listAccessibleProfiles(ListAccessibleProfilesRequest request, StreamObserver<ListAccessibleProfilesResponse> observer) {
            var response = ListAccessibleProfilesResponse.newBuilder().addProfiles(AccessibleProfile.newBuilder().setProfileId(FIRST_PROFILE.toString()).setLegalEntityId(FIRST.toString()).setLegalEntityDisplayName("Перша"));
            if (secondCompany) response.addProfiles(AccessibleProfile.newBuilder().setProfileId(SECOND_PROFILE.toString()).setLegalEntityId(SECOND.toString()).setLegalEntityDisplayName("Друга"));
            answer(observer, response.build());
        }
        @Override public void resolveProfileAccess(ResolveProfileAccessRequest request, StreamObserver<ResolveProfileAccessResponse> observer) {
            answer(observer, ResolveProfileAccessResponse.newBuilder().setAllowed(true).setUserId(request.getUserId()).setProfileId(request.getProfileId())
                    .setLegalEntityId((request.getProfileId().equals(FIRST_PROFILE.toString()) ? FIRST : SECOND).toString()).build());
        }
        @Override public void checkProfilePermission(CheckProfilePermissionRequest request, StreamObserver<CheckProfilePermissionResponse> observer) {
            answer(observer, CheckProfilePermissionResponse.newBuilder().setAllowed(!denied.contains(request.getLegalEntityId() + ":" + request.getFeatureCode())
                    && !denied.contains(request.getResourceType() + ":" + request.getResourceId())).build());
        }
    }
    private static final class Accounts extends AccountServiceGrpc.AccountServiceImplBase {
        @Override public void readAccount(ReadAccountRequest request, StreamObserver<Account> observer) {
            var iban = request.getAccountId().equals(SISTER_ACCOUNT.toString()) ? SISTER : request.getAccountId().equals(ACCOUNT.toString()) ? OWN : null;
            if (iban == null) { observer.onError(Status.NOT_FOUND.asRuntimeException()); return; }
            answer(observer, Account.newBuilder().setId(request.getAccountId()).setData(AccountDetails.newBuilder().setClientId(request.getClientId()).setAccountNumber(iban)).build());
        }
    }
    private static final class Payments extends PaymentBudgetServiceGrpc.PaymentBudgetServiceImplBase {
        @Override public void listBudgetPayments(ListBudgetPaymentsRequest request, StreamObserver<BudgetPayments> observer) {
            if (paymentOutage) { observer.onError(Status.UNAVAILABLE.asRuntimeException()); return; }
            answer(observer, BudgetPayments.newBuilder().addAllPayments(!request.getClientId().equals(FIRST.toString()) ? List.of()
                    : payments.stream().filter(payment -> request.getPaymentIdsCount() == 0 || request.getPaymentIdsList().contains(payment.getPaymentId())).toList()).build());
        }
    }
}
