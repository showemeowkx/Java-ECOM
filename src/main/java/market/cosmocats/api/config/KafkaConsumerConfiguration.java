package market.cosmocats.api.config;

import market.cosmocats.api.application.exception.OrderEventRejectedException;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.util.LinkedHashMap;
import java.util.Map;

@Configuration
public class KafkaConsumerConfiguration {

    /**
     * Retries a failing record twice, one second apart, then publishes it to {topic}.DLT on the same
     * partition. Records that can never succeed (rejected events, unreadable bytes) skip the retries.
     * Unreadable records are forwarded as raw bytes so they don't clash with the DLT's Avro schema.
     * Spring Boot plugs this bean into the default listener container factory.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<Object, Object> avroTemplate,
                                                 ProducerFactory<Object, Object> producerFactory,
                                                 @Value("${cosmocats.kafka.retry.attempts}") long retryAttempts,
                                                 @Value("${cosmocats.kafka.retry.interval-ms}") long retryIntervalMs) {
        KafkaTemplate<Object, Object> rawBytesTemplate = new KafkaTemplate<>(producerFactory,
                Map.of(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class));

        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, rawBytesTemplate);
        templates.put(Object.class, avroTemplate);

        DefaultErrorHandler handler = new DefaultErrorHandler(
                new DeadLetterPublishingRecoverer(templates),
                new FixedBackOff(retryIntervalMs, retryAttempts));
        handler.addNotRetryableExceptions(OrderEventRejectedException.class);
        return handler;
    }
}
