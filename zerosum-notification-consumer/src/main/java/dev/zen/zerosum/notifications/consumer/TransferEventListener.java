package dev.zen.zerosum.notifications.consumer;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class TransferEventListener {

    private final TransferEventHandler handler;

    public TransferEventListener(TransferEventHandler handler) {
        this.handler = handler;
    }

    @KafkaListener(topics = "${notifications.topic}", groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(ConsumerRecord<String, String> record) {
        handler.handle(record);
    }
}
