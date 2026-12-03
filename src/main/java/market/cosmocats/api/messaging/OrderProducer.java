package market.cosmocats.api.messaging;

import market.cosmocats.api.application.exception.OrderPublishingException;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class OrderProducer {

    private static final Logger log = LoggerFactory.getLogger(OrderProducer.class);

    private final KafkaTemplate<String, OrderPlacedEvent> kafkaTemplate;
    private final String topic;
    private final Duration sendTimeout;

    public OrderProducer(KafkaTemplate<String, OrderPlacedEvent> kafkaTemplate,
                         @Value("${cosmocats.kafka.topics.order-placed}") String topic,
                         @Value("${cosmocats.kafka.send-timeout}") Duration sendTimeout) {
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
        this.sendTimeout = sendTimeout;
    }

    /**
     * Publishes the event keyed by order number and blocks until the broker acknowledges it,
     * so callers only report success once the order is durably in Kafka.
     */
    public void sendOrder(OrderPlacedEvent event) {
        String key = event.getOrderNumber();
        try {
            SendResult<String, OrderPlacedEvent> result = kafkaTemplate.send(topic, key, event)
                    .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
            log.info("Published order {} for cat '{}' to {}-{}@{}", key, event.getCustomerCatName(),
                    result.getRecordMetadata().topic(),
                    result.getRecordMetadata().partition(),
                    result.getRecordMetadata().offset());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure(key, e);
        } catch (ExecutionException e) {
            throw failure(key, e.getCause());
        } catch (TimeoutException | RuntimeException e) {
            throw failure(key, e);
        }
    }

    private OrderPublishingException failure(String key, Throwable cause) {
        log.error("Failed to publish order {} to {}", key, topic, cause);
        return new OrderPublishingException("Order " + key + " could not be placed, please retry later", cause);
    }
}
