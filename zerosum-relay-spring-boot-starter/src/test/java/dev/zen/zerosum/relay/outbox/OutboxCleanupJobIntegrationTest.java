package dev.zen.zerosum.relay.outbox;

import static org.assertj.core.api.Assertions.*;

import dev.zen.zerosum.relay.outbox.support.PostgresTestSupport;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OutboxCleanupJobIntegrationTest extends PostgresTestSupport {

    private static final Duration RETENTION = Duration.ofDays(3);

    private OutboxCleanupJob job(int batchSize) {
        return new OutboxCleanupJob(jdbc, RETENTION, batchSize);
    }

    private UUID insertRowAged(Duration age) {
        UUID id = UUID.randomUUID();
        jdbc.sql(
                        """
                    insert into outbox (id, aggregatetype, aggregateid, type, event_version, payload, created_at)
                    values (:id, 'thing', 'a-1', 'ThingHappened', 1, cast('{}' as jsonb),
                            now() - make_interval(secs => :seconds))
                    """)
                .param("id", id)
                .param("seconds", age.toSeconds())
                .update();
        return id;
    }

    private List<UUID> remainingIds() {
        return jdbc.sql("select id from outbox").query(UUID.class).list();
    }

    @Test
    void deletesOnlyRowsOlderThanTheRetention() {
        insertRowAged(Duration.ofDays(5));
        insertRowAged(Duration.ofDays(3).plusMinutes(1));
        UUID recent = insertRowAged(Duration.ofDays(2));
        UUID fresh = insertRowAged(Duration.ZERO);

        int deleted = job(1000).purge();

        assertThat(deleted).isEqualTo(2);
        assertThat(remainingIds()).containsExactlyInAnyOrder(recent, fresh);
    }

    @Test
    void deletesAcrossSeveralBatches() {
        for (int i = 0; i < 25; i++) {
            insertRowAged(Duration.ofDays(5));
        }
        insertRowAged(Duration.ofDays(1));
        insertRowAged(Duration.ZERO);

        int deleted = job(10).purge();

        assertThat(deleted).isEqualTo(25);
        assertThat(outboxRows()).isEqualTo(2);
    }

    @Test
    void deletesAnExactMultipleOfTheBatchSizeToo() {
        for (int i = 0; i < 20; i++) {
            insertRowAged(Duration.ofDays(5));
        }

        assertThat(job(10).purge()).isEqualTo(20);
        assertThat(outboxRows()).isZero();
    }

    @Test
    void runningItAgainDeletesNothing() {
        insertRowAged(Duration.ofDays(5));

        assertThat(job(10).purge()).isEqualTo(1);
        assertThat(job(10).purge()).isZero();
    }

    @Test
    void anEmptyTableIsFine() {
        assertThat(job(10).purge()).isZero();
    }

    @Test
    void runOnceDeletesRows() {
        insertRowAged(Duration.ofDays(5));

        job(10).runOnce();

        assertThat(outboxRows()).isZero();
    }

    @Test
    void runOnceNeverThrowsEvenWhenTheDatabaseFails() {
        dropOutboxTable();

        assertThatCode(() -> job(10).runOnce()).doesNotThrowAnyException();
    }

    @Test
    void rejectsInvalidSettings() {
        assertThatThrownBy(() -> new OutboxCleanupJob(jdbc, Duration.ZERO, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutboxCleanupJob(jdbc, Duration.ofDays(-1), 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutboxCleanupJob(jdbc, null, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OutboxCleanupJob(jdbc, RETENTION, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
