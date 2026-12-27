package dev.zen.zerosum.notifications.events;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record TransferCompletedEvent(
        UUID transferId,
        String reference,
        String description,
        String currency,
        Instant createdAt,
        List<Entry> entries) {
    public record Entry(UUID accountId, String direction, long amountMinor) {}
}
