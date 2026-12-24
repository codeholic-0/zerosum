package dev.zen.zerosum.notifications.consumer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.springframework.stereotype.Component;

/** In-memory record of what was processed: bounded, thread-safe, used by tests. */
@Component
public class ReceivedEvents {

    private static final int MAX_KEPT = 1000;

    private final Deque<ReceivedEvent> events = new ArrayDeque<>();
    private long total;

    public synchronized void add(ReceivedEvent event) {
        events.addLast(event);
        total++;
        while (events.size() > MAX_KEPT) {
            events.removeFirst();
        }
    }

    /** The most recent events, oldest first (at most 1000). */
    public synchronized List<ReceivedEvent> all() {
        return List.copyOf(events);
    }

    /** How many events were processed since startup, including ones no longer kept. */
    public synchronized long total() {
        return total;
    }

    public synchronized void clear() {
        events.clear();
        total = 0;
    }
}
