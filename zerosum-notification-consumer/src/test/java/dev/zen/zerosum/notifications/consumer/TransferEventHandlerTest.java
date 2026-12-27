package dev.zen.zerosum.notifications.consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.zen.zerosum.notifications.config.JsonConfig;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class TransferEventHandlerTest {

    private static final String TRANSFER_ID = "6f0c3a52-6b1e-4d1e-9c11-5d7b0b1f2a10";

    private static final String VALID =
            """
            {"transferId":"6f0c3a52-6b1e-4d1e-9c11-5d7b0b1f2a10","reference":"inv-1",
             "description":"Customer payment","currency":"USD","createdAt":"2026-11-01T10:15:30Z",
             "entries":[
               {"accountId":"a1a1a1a1-0000-4000-8000-000000000001","direction":"DEBIT","amountMinor":5000},
               {"accountId":"b2b2b2b2-0000-4000-8000-000000000002","direction":"CREDIT","amountMinor":5000}]}""";

    private final ReceivedEvents received = new ReceivedEvents();
    private final TransferEventHandler handler =
            new TransferEventHandler(new JsonConfig().jsonMapper(), received);

    private static ConsumerRecord<String, String> record(
            String value, String eventType, String eventVersion) {
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>("zerosum.transfer.events", 2, 41L, TRANSFER_ID, value);
        record.headers().add("id", "evt-1".getBytes(UTF_8));
        if (eventType != null) {
            record.headers().add("eventType", eventType.getBytes(UTF_8));
        }
        if (eventVersion != null) {
            record.headers().add("eventVersion", eventVersion.getBytes(UTF_8));
        }
        return record;
    }

    @Test
    void aValidEventIsStoredWithWhereItCameFrom() {
        handler.handle(record(VALID, "TransferCompleted", "1"));

        assertThat(received.all()).hasSize(1);
        ReceivedEvent stored = received.all().get(0);
        assertThat(stored.eventId()).isEqualTo("evt-1");
        assertThat(stored.key()).isEqualTo(TRANSFER_ID);
        assertThat(stored.partition()).isEqualTo(2);
        assertThat(stored.offset()).isEqualTo(41L);
        assertThat(stored.event().transferId()).isEqualTo(UUID.fromString(TRANSFER_ID));
        assertThat(stored.event().currency()).isEqualTo("USD");
        assertThat(stored.event().entries()).hasSize(2);
        assertThat(stored.event().entries().get(0).direction()).isEqualTo("DEBIT");
        assertThat(stored.event().entries().get(0).amountMinor()).isEqualTo(5000L);
    }

    @Test
    void fieldsAddedByTheProducerLaterAreIgnored() {
        String withExtras =
                VALID.replace("\"currency\":\"USD\"", "\"currency\":\"USD\",\"newField\":\"x\"")
                        .replace(
                                "\"direction\":\"DEBIT\"",
                                "\"direction\":\"DEBIT\",\"memo\":\"y\"");

        handler.handle(record(withExtras, "TransferCompleted", "1"));

        assertThat(received.all()).hasSize(1);
    }

    @Test
    void otherEventTypesAreIgnored() {
        handler.handle(record("{\"anything\":true}", "SomethingElse", "1"));

        assertThat(received.all()).isEmpty();
    }

    @Test
    void aMissingEventTypeHeaderIsAnError() {
        assertThatThrownBy(() -> handler.handle(record(VALID, null, "1")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("eventType");

        assertThat(received.all()).isEmpty();
    }

    @Test
    void anUnsupportedVersionIsAnErrorNotSomethingToSkip() {
        assertThatThrownBy(() -> handler.handle(record(VALID, "TransferCompleted", "2")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported")
                .hasMessageContaining("'2'");

        assertThat(received.all()).isEmpty();
    }

    @Test
    void aMissingVersionHeaderIsAnError() {
        assertThatThrownBy(() -> handler.handle(record(VALID, "TransferCompleted", null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unsupported");
    }

    @Test
    void malformedJsonIsAnErrorAndStoresNothing() {
        assertThatThrownBy(() -> handler.handle(record("{not json", "TransferCompleted", "1")))
                .isInstanceOf(RuntimeException.class);

        assertThat(received.all()).isEmpty();
    }
}
