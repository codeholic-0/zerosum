package dev.zen.zerosum.relay.outbox;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Deletes outbox rows older than the retention period, one short transaction per batch.
 *
 * <p>Safe to run on several instances at once ({@code FOR UPDATE SKIP LOCKED}). Debezium reads the
 * write-ahead log rather than the table, so deleting delivered rows does not affect delivery.
 */
public class OutboxCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(OutboxCleanupJob.class);

    private final JdbcClient jdbc;
    private final long retentionSeconds;
    private final int batchSize;

    public OutboxCleanupJob(JdbcClient jdbc, Duration retention, int batchSize) {
        if (retention == null || retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("retention must be positive: " + retention);
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1: " + batchSize);
        }
        this.jdbc = jdbc;
        this.retentionSeconds = retention.toSeconds();
        this.batchSize = batchSize;
    }

    /** One scheduled run. Never throws, so a database hiccup cannot stop the schedule. */
    public void runOnce() {
        try {
            int deleted = purge();
            if (deleted > 0) {
                log.info("Deleted {} outbox rows past retention", deleted);
            }
        } catch (RuntimeException e) {
            log.warn("Outbox cleanup failed; it will try again on the next run", e);
        }
    }

    /** Deletes every row older than the retention period and returns how many were deleted. */
    public int purge() {
        int total = 0;
        int deleted;
        do {
            // Not @Transactional on purpose: each batch commits on its own.
            deleted =
                    jdbc.sql(
                                    """
                                    delete from outbox
                                     where id in (
                                           select id from outbox
                                            where created_at < now() - make_interval(secs => :seconds)
                                            order by created_at
                                            limit :batch
                                              for update skip locked)
                                    """)
                            .param("seconds", retentionSeconds)
                            .param("batch", batchSize)
                            .update();
            total += deleted;
        } while (deleted == batchSize);
        return total;
    }
}
