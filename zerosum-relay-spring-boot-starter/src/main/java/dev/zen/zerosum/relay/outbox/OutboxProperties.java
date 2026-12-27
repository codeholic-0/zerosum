package dev.zen.zerosum.relay.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings under {@code relay.outbox}. The whole feature is switched off with {@code
 * relay.outbox.enabled=false}, which is handled by the autoconfiguration's condition.
 *
 * @param validateSchema check at startup that the outbox table exists with the expected columns
 * @param cleanup periodic deletion of old outbox rows (off unless enabled)
 */
@ConfigurationProperties(prefix = "relay.outbox")
public record OutboxProperties(
        @DefaultValue("true") boolean validateSchema, @DefaultValue Cleanup cleanup) {

    /**
     * Deletes outbox rows older than the retention period, in small batches. Only enable this when
     * something delivers the rows (Debezium): a row deleted before it was delivered is lost.
     *
     * @param enabled whether the job runs at all
     * @param retention how old a row must be before it may be deleted
     * @param interval pause between runs, measured from the end of the previous run
     * @param initialDelay pause before the first run after startup
     * @param batchSize rows deleted per transaction, so locks stay short
     */
    public record Cleanup(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("P3D") Duration retention,
            @DefaultValue("PT1H") Duration interval,
            @DefaultValue("PT1M") Duration initialDelay,
            @DefaultValue("1000") int batchSize) {}
}
