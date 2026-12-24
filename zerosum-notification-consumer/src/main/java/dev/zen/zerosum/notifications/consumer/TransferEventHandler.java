package dev.zen.zerosum.notifications.consumer;

import dev.zen.zerosum.notifications.events.TransferCompletedEvent;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns one Kafka record into a processed event. Kept free of Kafka infrastructure so it can be
 * tested directly.
 */
@Component
public class TransferEventHandler {

    static final String EVENT_TYPE = "TransferCompleted";
    static final String SUPPORTED_VERSION = "1";

    private static final Logger log = LoggerFactory.getLogger(TransferEventHandler.class);

    private final JsonMapper jsonMapper;
    private final ReceivedEvents received;

    public TransferEventHandler(JsonMapper jsonMapper, ReceivedEvents received) {
        this.jsonMapper = jsonMapper;
        this.received = received;
    }

    public void handle(ConsumerRecord<String, String> record) {
        String type = header(record, "eventType");
        if (type == null) {
            throw new IllegalStateException(
                    "Record at " + position(record) + " has no eventType header");
        }
        if (!EVENT_TYPE.equals(type)) {
            log.debug("Ignoring event of type {} at {}", type, position(record));
            return;
        }

        String version = header(record, "eventVersion");
        if (!SUPPORTED_VERSION.equals(version)) {
            throw new IllegalStateException(
                    "Unsupported "
                            + EVENT_TYPE
                            + " version '"
                            + version
                            + "' at "
                            + position(record));
        }

        TransferCompletedEvent event =
                jsonMapper.readValue(record.value(), TransferCompletedEvent.class);
        received.add(
                new ReceivedEvent(
                        header(record, "id"),
                        record.key(),
                        record.partition(),
                        record.offset(),
                        event));
        log.info(
                "Transfer {} completed in {} with {} entries (partition {}, offset {})",
                event.transferId(),
                event.currency(),
                event.entries() == null ? 0 : event.entries().size(),
                record.partition(),
                record.offset());
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static String position(ConsumerRecord<?, ?> record) {
        return record.topic() + "-" + record.partition() + "@" + record.offset();
    }
}
