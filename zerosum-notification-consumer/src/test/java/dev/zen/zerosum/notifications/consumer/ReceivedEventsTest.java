package dev.zen.zerosum.notifications.consumer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ReceivedEventsTest {

    private static ReceivedEvent event(int n) {
        return new ReceivedEvent("e" + n, "k" + n, 0, n, null);
    }

    @Test
    void startsEmpty() {
        ReceivedEvents received = new ReceivedEvents();

        assertThat(received.all()).isEmpty();
        assertThat(received.total()).isZero();
    }

    @Test
    void keepsEventsInArrivalOrder() {
        ReceivedEvents received = new ReceivedEvents();
        received.add(event(1));
        received.add(event(2));

        assertThat(received.all()).extracting(ReceivedEvent::eventId).containsExactly("e1", "e2");
        assertThat(received.total()).isEqualTo(2);
    }

    @Test
    void keepsOnlyTheMostRecentThousandButCountsAll() {
        ReceivedEvents received = new ReceivedEvents();
        for (int i = 0; i < 1005; i++) {
            received.add(event(i));
        }

        assertThat(received.all()).hasSize(1000);
        assertThat(received.all().get(0).eventId()).isEqualTo("e5");
        assertThat(received.all().get(999).eventId()).isEqualTo("e1004");
        assertThat(received.total()).isEqualTo(1005);
    }

    @Test
    void clearResetsEverything() {
        ReceivedEvents received = new ReceivedEvents();
        received.add(event(1));

        received.clear();

        assertThat(received.all()).isEmpty();
        assertThat(received.total()).isZero();
    }
}
