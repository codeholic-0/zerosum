package dev.zen.zerosum.relay.outbox;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration(
        afterName = "org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration")
@ConditionalOnClass(JdbcClient.class)
@ConditionalOnProperty(
        prefix = "relay.outbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    OutboxPublisher outboxPublisher(JdbcClient jdbc, ObjectProvider<ObjectMapper> objectMapper) {
        // Prefer the application's mapper (so payloads follow its settings); fall back
        // to a
        // default.
        return new OutboxPublisher(
                jdbc, objectMapper.getIfAvailable(() -> JsonMapper.builder().build()));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "relay.outbox",
            name = "validate-schema",
            havingValue = "true",
            matchIfMissing = true)
    OutboxSchemaValidator outboxSchemaValidator(JdbcClient jdbc) {
        return new OutboxSchemaValidator(jdbc);
    }

    /**
     * Only exists when relay.outbox.cleanup.enabled=true. It switches on Spring's scheduling
     * support itself, so adopters do not need their own @EnableScheduling for this to work.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "relay.outbox.cleanup", name = "enabled", havingValue = "true")
    @EnableScheduling
    static class CleanupConfiguration {

        @Bean
        @ConditionalOnMissingBean
        OutboxCleanupJob outboxCleanupJob(JdbcClient jdbc, OutboxProperties properties) {
            OutboxProperties.Cleanup cleanup = properties.cleanup();
            return new OutboxCleanupJob(jdbc, cleanup.retention(), cleanup.batchSize());
        }

        @Bean
        SchedulingConfigurer outboxCleanupSchedule(
                OutboxCleanupJob job, OutboxProperties properties) {
            OutboxProperties.Cleanup cleanup = properties.cleanup();
            return registrar ->
                    registrar.addFixedDelayTask(
                            new FixedDelayTask(
                                    job::runOnce, cleanup.interval(), cleanup.initialDelay()));
        }
    }
}
