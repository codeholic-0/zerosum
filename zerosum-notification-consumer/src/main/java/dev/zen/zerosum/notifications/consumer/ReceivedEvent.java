package dev.zen.zerosum.notifications.consumer;

import dev.zen.zerosum.notifications.events.TransferCompletedEvent;

/** A processed event together with where it came from. */
public record ReceivedEvent(
        String eventId, String key, int partition, long offset, TransferCompletedEvent event) {}
