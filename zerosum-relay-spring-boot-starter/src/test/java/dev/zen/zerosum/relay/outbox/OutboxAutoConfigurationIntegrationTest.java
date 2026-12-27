package dev.zen.zerosum.relay.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.zen.zerosum.relay.outbox.support.PostgresTestSupport;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

class OutboxAutoConfigurationIntegrationTest extends PostgresTestSupport {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OutboxAutoConfiguration.class))
                .withBean(JdbcClient.class, () -> jdbc);
    }

    @Test
    void registersThePublisherAndTheValidatorByDefault() {
        runner().run(
                        context ->
                                assertThat(context)
                                        .hasNotFailed()
                                        .hasSingleBean(OutboxPublisher.class)
                                        .hasSingleBean(OutboxSchemaValidator.class));
    }

    @Test
    void thePublisherWorksWithTheFallbackObjectMapper() {
        runner().run(
                        context -> {
                            OutboxPublisher publisher = context.getBean(OutboxPublisher.class);

                            transaction.executeWithoutResult(
                                    status ->
                                            publisher.publish(
                                                    new OutboxEvent(
                                                            "transfer", "t-1", "X", 1, "plain")));

                            assertThat(outboxRows()).isEqualTo(1);
                        });
    }

    @Test
    void theWholeFeatureCanBeDisabled() {
        runner().withPropertyValues("relay.outbox.enabled=false")
                .run(
                        context ->
                                assertThat(context)
                                        .hasNotFailed()
                                        .doesNotHaveBean(OutboxPublisher.class)
                                        .doesNotHaveBean(OutboxSchemaValidator.class));
    }

    @Test
    void validationCanBeSwitchedOffWhileKeepingThePublisher() {
        dropOutboxTable();

        runner().withPropertyValues("relay.outbox.validate-schema=false")
                .run(
                        context ->
                                assertThat(context)
                                        .hasNotFailed()
                                        .hasSingleBean(OutboxPublisher.class)
                                        .doesNotHaveBean(OutboxSchemaValidator.class));
    }

    @Test
    void startupFailsWithAClearMessageWhenTheTableIsMissing() {
        dropOutboxTable();

        runner().run(
                        context ->
                                assertThat(context)
                                        .hasFailed()
                                        .getFailure()
                                        .hasStackTraceContaining("'outbox' table does not exist"));
    }

    @Test
    void anApplicationDefinedPublisherWins() {
        OutboxPublisher custom = new OutboxPublisher(jdbc, JsonMapper.builder().build());

        runner().withBean(OutboxPublisher.class, () -> custom)
                .run(
                        context -> {
                            assertThat(context).hasSingleBean(OutboxPublisher.class);
                            assertThat(context.getBean(OutboxPublisher.class)).isSameAs(custom);
                        });
    }

    @Test
    void cleanupIsOffByDefault() {
        runner().run(
                        context ->
                                assertThat(context)
                                        .hasNotFailed()
                                        .doesNotHaveBean(OutboxCleanupJob.class));
    }

    @Test
    void cleanupCanBeSwitchedOn() {
        runner().withPropertyValues(
                        "relay.outbox.cleanup.enabled=true",
                        "relay.outbox.cleanup.initial-delay=P1D")
                .run(
                        context ->
                                assertThat(context)
                                        .hasNotFailed()
                                        .hasSingleBean(OutboxCleanupJob.class));
    }

    @Test
    void enabledCleanupRunsOnItsOwnWithoutTheApplicationEnablingScheduling() {
        jdbc.sql(
                        """
                    insert into outbox (id, aggregatetype, aggregateid, type, event_version, payload, created_at)
                    values (gen_random_uuid(), 'thing', 'a-1', 'ThingHappened', 1, cast('{}' as jsonb),
                            now() - interval '10 days')
                    """)
                .update();

        runner().withPropertyValues(
                        "relay.outbox.cleanup.enabled=true",
                        "relay.outbox.cleanup.initial-delay=PT0S",
                        "relay.outbox.cleanup.interval=PT1S")
                .run(
                        context ->
                                await().atMost(Duration.ofSeconds(20))
                                        .untilAsserted(() -> assertThat(outboxRows()).isZero()));
    }
}
