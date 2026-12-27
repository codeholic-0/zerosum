package dev.zen.zerosum.ledger.pipeline;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.zen.zerosum.relay.outbox.OutboxCleanupJob;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.ObjectMapper;

/**
 * Posts transfers through the real HTTP API and reads the result from Kafka, with Debezium doing
 * the delivery in between. The cleanup job's own timers are pushed a day out so only the test
 * triggers it.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "relay.outbox.cleanup.enabled=true",
            "relay.outbox.cleanup.initial-delay=P1D",
            "zerosum.idempotency.cleanup-initial-delay=P1D"
        })
class PipelineEndToEndIntegrationTest {

    private static final String TRANSFER_TOPIC = "zerosum.transfer.events";
    private static final String PROBE_TOPIC = "zerosum.probe.events";
    private static final String CONNECTOR = "zerosum-outbox";

    private static final Network NETWORK = Network.newNetwork();

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
                    .withNetwork(NETWORK)
                    .withNetworkAliases("postgres")
                    .withDatabaseName("zerosum_ledger")
                    .withCommand(
                            "postgres",
                            "-c",
                            "wal_level=logical",
                            "-c",
                            "max_wal_senders=10",
                            "-c",
                            "max_replication_slots=10");

    private static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"))
                    .withNetwork(NETWORK)
                    .withNetworkAliases("kafka")
                    .withListener("kafka:19092");

    private static final GenericContainer<?> CONNECT =
            new GenericContainer<>(DockerImageName.parse("quay.io/debezium/connect:3.5.2.Final"))
                    .withNetwork(NETWORK)
                    .withNetworkAliases("connect")
                    .withEnv("BOOTSTRAP_SERVERS", "kafka:19092")
                    .withEnv("GROUP_ID", "zerosum-connect-test")
                    .withEnv("CONFIG_STORAGE_TOPIC", "_connect_configs")
                    .withEnv("OFFSET_STORAGE_TOPIC", "_connect_offsets")
                    .withEnv("STATUS_STORAGE_TOPIC", "_connect_status")
                    .withEnv("CONFIG_STORAGE_REPLICATION_FACTOR", "1")
                    .withEnv("OFFSET_STORAGE_REPLICATION_FACTOR", "1")
                    .withEnv("STATUS_STORAGE_REPLICATION_FACTOR", "1")
                    .withExposedPorts(8083)
                    .waitingFor(
                            Wait.forHttp("/connectors")
                                    .forStatusCode(200)
                                    .withStartupTimeout(Duration.ofMinutes(3)));
    private static final HttpClient HTTP =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static volatile boolean connectorReady;

    static {
        POSTGRES.start();
        KAFKA.start();
        CONNECT.start();
    }

    @Value("${local.server.port}")
    int port;

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired OutboxCleanupJob cleanupJob;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        var header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), UTF_8);
    }

    /**
     * Runs after the Spring context started, so Flyway has already created the outbox table the
     * connector's publication needs. Registered once; PUT is idempotent anyway.
     */
    @BeforeEach
    void connectorIsRunning() throws Exception {
        if (connectorReady) {
            return;
        }
        String template =
                Files.readString(
                        Path.of("..", "deploy", "connectors", "outbox-connector.json.template"));
        String config =
                template.replace("${POSTGRES_USER}", POSTGRES.getUsername())
                        .replace("${POSTGRES_PASSWORD}", POSTGRES.getPassword());

        HttpResponse<String> response =
                send("PUT", connectUrl("/connectors/" + CONNECTOR + "/config"), config, null);
        assertThat(response.statusCode()).as(response.body()).isIn(200, 201);

        await().atMost(Duration.ofSeconds(90))
                .pollInterval(Duration.ofSeconds(1))
                .untilAsserted(
                        () ->
                                assertThat(connectorStates())
                                        .hasSizeGreaterThanOrEqualTo(2)
                                        .containsOnly("RUNNING"));
        connectorReady = true;
    }

    @Test
    void aPostedTransferArrivesExactlyOnceWithTheDocumentedContract() throws Exception {
        String cash = createAccount("CASH", "ASSET");
        String sales = createAccount("SALES", "REVENUE");

        String transferId = postTransfer(cash, sales, 5000, UUID.randomUUID().toString());

        List<ConsumerRecord<String, String>> messages =
                collect(TRANSFER_TOPIC, transferId, Duration.ofSeconds(60), Duration.ofSeconds(5));
        assertThat(messages).as("exactly one message for the transfer").hasSize(1);

        ConsumerRecord<String, String> message = messages.get(0);
        assertThat(message.key()).isEqualTo(transferId);
        assertThat(header(message, "eventType")).isEqualTo("TransferCompleted");
        assertThat(header(message, "eventVersion")).isEqualTo("1");
        String outboxId =
                jdbc.queryForObject(
                        "select id::text from outbox where aggregateid = ?",
                        String.class,
                        transferId);
        assertThat(header(message, "id")).isEqualTo(outboxId);

        Map<String, Object> payload = readMap(message.value());
        // All optional fields are populated in postTransfer because Debezium's EventRouter
        // defaults table.json.payload.null.behavior to "ignore", omitting keys whose value is null.
        assertThat(payload.keySet())
                .containsExactlyInAnyOrder(
                        "transferId",
                        "reference",
                        "description",
                        "currency",
                        "createdAt",
                        "entries");
        assertThat(payload.get("transferId")).isEqualTo(transferId);
        assertThat(payload.get("reference")).isEqualTo("e2e");
        assertThat(payload.get("description")).isEqualTo("e2e transfer");
        assertThat(payload.get("currency")).isEqualTo("USD");
        assertThat((List<?>) payload.get("entries")).hasSize(2);
    }

    @Test
    void aReplayedRequestProducesNoSecondMessage() throws Exception {
        String cash = createAccount("CASH", "ASSET");
        String sales = createAccount("SALES", "REVENUE");
        String key = UUID.randomUUID().toString();

        String first = postTransfer(cash, sales, 700, key);
        String replay = postTransfer(cash, sales, 700, key);

        assertThat(replay).isEqualTo(first);
        assertThat(collect(TRANSFER_TOPIC, first, Duration.ofSeconds(60), Duration.ofSeconds(8)))
                .hasSize(1);
    }

    // ---- helpers ------------------------------------------------------------------------------

    @Test
    void deletingOldOutboxRowsProducesNoMessages() throws Exception {
        // A row of its own aggregate type goes to its own topic and never touches the others.
        String probeId = "probe-" + UUID.randomUUID();
        jdbc.update(
                """
                insert into outbox (id, aggregatetype, aggregateid, type, event_version, payload, created_at)
                values (?, 'probe', ?, 'CleanupProbe', 1, cast('{"hello":"world"}' as jsonb),
                        now() - interval '10 days')
                """,
                UUID.randomUUID(),
                probeId);

        assertThat(collect(PROBE_TOPIC, probeId, Duration.ofSeconds(60), Duration.ofSeconds(3)))
                .as("delivered once by CDC")
                .hasSize(1);

        int deleted = cleanupJob.purge();

        assertThat(deleted).isGreaterThanOrEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from outbox where aggregateid = ?",
                                Long.class,
                                probeId))
                .isZero();
        assertThat(collect(PROBE_TOPIC, probeId, Duration.ofSeconds(30), Duration.ofSeconds(8)))
                .as("the delete produced no extra message")
                .hasSize(1);
    }

    private String createAccount(String code, String type) throws Exception {
        String json =
                """
                {"code":"%s-%s","name":"%s","currency":"USD","type":"%s"}"""
                        .formatted(code, UUID.randomUUID(), code, type);
        HttpResponse<String> response = send("POST", ledgerUrl("/accounts"), json, null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return (String) readMap(response.body()).get("id");
    }

    private String postTransfer(String debit, String credit, long amount, String idempotencyKey)
            throws Exception {
        String json =
                """
                {"reference":"e2e","description":"e2e transfer","currency":"USD","legs":[
                  {"accountId":"%s","direction":"DEBIT","amountMinor":%d},
                  {"accountId":"%s","direction":"CREDIT","amountMinor":%d}]}"""
                        .formatted(debit, amount, credit, amount);
        HttpResponse<String> response = send("POST", ledgerUrl("/transfers"), json, idempotencyKey);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return (String) readMap(response.body()).get("id");
    }

    /**
     * Reads the topic from the beginning with a fresh consumer group, collecting records with the
     * given key. After the first one shows up it keeps listening for the quiet period, so a
     * duplicate (or a message produced by something that should have produced none) is caught.
     */
    private List<ConsumerRecord<String, String>> collect(
            String topic, String key, Duration timeout, Duration quietPeriod) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer =
                new KafkaConsumer<>(
                        Map.of(
                                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG,
                                KAFKA.getBootstrapServers(),
                                ConsumerConfig.GROUP_ID_CONFIG,
                                "e2e-" + UUID.randomUUID(),
                                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG,
                                "earliest",
                                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG,
                                "false",
                                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG,
                                StringDeserializer.class,
                                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                                StringDeserializer.class))) {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + timeout.toNanos();
            long quietUntil = Long.MAX_VALUE;
            while (System.nanoTime() < deadline && System.nanoTime() < quietUntil) {
                for (ConsumerRecord<String, String> record :
                        consumer.poll(Duration.ofMillis(500))) {
                    if (key.equals(record.key())) {
                        found.add(record);
                        if (quietUntil == Long.MAX_VALUE) {
                            quietUntil = System.nanoTime() + quietPeriod.toNanos();
                        }
                    }
                }
            }
        }
        return found;
    }

    private List<String> connectorStates() throws Exception {
        HttpResponse<String> response =
                send("GET", connectUrl("/connectors/" + CONNECTOR + "/status"), null, null);
        if (response.statusCode() != 200) {
            return List.of("UNAVAILABLE");
        }
        Map<String, Object> status = readMap(response.body());
        List<String> states = new ArrayList<>();
        states.add(String.valueOf(((Map<?, ?>) status.get("connector")).get("state")));
        for (Object task : (List<?>) status.get("tasks")) {
            states.add(String.valueOf(((Map<?, ?>) task).get("state")));
        }
        return states;
    }

    private HttpResponse<String> send(String method, String url, String body, String idempotencyKey)
            throws Exception {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "application/json")
                        .method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(body));
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String ledgerUrl(String path) {
        return "http://localhost:" + port + path;
    }

    private String connectUrl(String path) {
        return "http://" + CONNECT.getHost() + ":" + CONNECT.getMappedPort(8083) + path;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        return objectMapper.readValue(json, Map.class);
    }
}
