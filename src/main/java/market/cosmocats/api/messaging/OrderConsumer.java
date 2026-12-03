package market.cosmocats.api.messaging;

import market.cosmocats.api.application.service.OrderService;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

@Component
public class OrderConsumer {

    private static final Logger log = LoggerFactory.getLogger(OrderConsumer.class);

    private final OrderService orderService;

    public OrderConsumer(OrderService orderService) {
        this.orderService = orderService;
    }

    /**
     * Stores every order published to order-placed. Failures are handled by the container's
     * error handler: retried, then sent to the dead-letter topic (see KafkaConsumerConfiguration).
     */
    @KafkaListener(topics = "${cosmocats.kafka.topics.order-placed}")
    public void consumeOrder(OrderPlacedEvent event,
                             @Header(KafkaHeaders.RECEIVED_PARTITION) int partition,
                             @Header(KafkaHeaders.OFFSET) long offset) {
        if (orderService.saveOrder(event)) {
            log.info("Saved order {} for cat '{}' ({} items, total {}) from partition {} offset {}",
                    event.getOrderNumber(), event.getCustomerCatName(), event.getItems().size(),
                    event.getTotalAmount(), partition, offset);
        } else {
            log.warn("Skipped order {} from partition {} offset {}: already saved (redelivered event)",
                    event.getOrderNumber(), partition, offset);
        }
    }
}
