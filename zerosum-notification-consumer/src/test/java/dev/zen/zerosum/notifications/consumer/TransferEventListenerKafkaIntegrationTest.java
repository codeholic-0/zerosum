package dev.zen.zerosum.notifications.consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
class TransferEventListenerKafkaIntegrationTest {

    private static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));

    static {
        KAFKA.start();
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired ReceivedEvents received;

    @Value("${notifications.topic}")
    String topic;

    @BeforeEach
    void clear() {
        received.clear();
    }

    @Test
    void aRecordOnTheTopicIsProcessedByTheListener() throws Exception {
        String transferId = UUID.randomUUID().toString();

        send(transferId, event(transferId), "TransferCompleted", "1");

        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () ->
                                assertThat(received.all())
                                        .extracting(ReceivedEvent::key)
                                        .containsExactly(transferId));
        ReceivedEvent stored = received.all().get(0);
        assertThat(stored.eventId()).isEqualTo("evt-1");
        assertThat(stored.event().transferId()).isEqualTo(UUID.fromString(transferId));
    }

    @Test
    void anEventOfAnotherTypeOnTheSameTopicIsIgnored() throws Exception {
        String ignored = UUID.randomUUID().toString();
        String handled = UUID.randomUUID().toString();

        send(ignored, "{\"anything\":true}", "SomethingElse", "1");
        send(handled, event(handled), "TransferCompleted", "1");

        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(
                        () ->
                                assertThat(received.all())
                                        .extracting(ReceivedEvent::key)
                                        .contains(handled));
        assertThat(received.all()).extracting(ReceivedEvent::key).doesNotContain(ignored);
    }

    private String event(String transferId) {
        return """
        {"transferId":"%s","reference":"r","description":"d","currency":"USD",
         "createdAt":"2026-11-01T10:15:30Z",
         "entries":[{"accountId":"a1a1a1a1-0000-4000-8000-000000000001","direction":"DEBIT","amountMinor":100},
                    {"accountId":"b2b2b2b2-0000-4000-8000-000000000002","direction":"CREDIT","amountMinor":100}]}"""
                .formatted(transferId);
    }

    private void send(String key, String value, String eventType, String eventVersion)
            throws Exception {
        try (KafkaProducer<String, String> producer =
                new KafkaProducer<>(
                        Map.<String, Object>of(
                                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG,
                                KAFKA.getBootstrapServers(),
                                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG,
                                StringSerializer.class,
                                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG,
                                StringSerializer.class))) {
            ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, value);
            record.headers().add("id", "evt-1".getBytes(UTF_8));
            record.headers().add("eventType", eventType.getBytes(UTF_8));
            record.headers().add("eventVersion", eventVersion.getBytes(UTF_8));
            producer.send(record).get();
        }
    }
}
