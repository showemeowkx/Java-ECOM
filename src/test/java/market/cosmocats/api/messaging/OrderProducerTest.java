package market.cosmocats.api.messaging;

import market.cosmocats.api.application.exception.OrderPublishingException;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.SerializationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderProducerTest {

    private static final String TOPIC = "order-placed";
    private static final String ORDER_NUMBER = "0a662d45-d0c3-46bd-8eba-18eca4e07cf9";

    @Mock
    private KafkaTemplate<String, OrderPlacedEvent> kafkaTemplate;

    private OrderProducer producer;
    private OrderPlacedEvent event;

    @BeforeEach
    void setUp() {
        producer = new OrderProducer(kafkaTemplate, TOPIC, Duration.ofMillis(200));
        event = OrderPlacedEvent.newBuilder()
                .setOrderNumber(ORDER_NUMBER)
                .setCustomerCatName("Barsik")
                .setPlacedAt(Instant.parse("2026-12-03T12:00:00Z"))
                .setItems(List.of())
                .setTotalAmount(new BigDecimal("0.00"))
                .build();
    }

    @Test
    void sendOrder_shouldPublishToTopicKeyedByOrderNumberAndWaitForAck() {
        when(kafkaTemplate.send(TOPIC, ORDER_NUMBER, event)).thenReturn(CompletableFuture.completedFuture(acked()));

        producer.sendOrder(event);

        verify(kafkaTemplate).send(TOPIC, ORDER_NUMBER, event);
    }

    @Test
    void sendOrder_shouldWrapBrokerFailure() {
        when(kafkaTemplate.send(TOPIC, ORDER_NUMBER, event))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        assertThatThrownBy(() -> producer.sendOrder(event))
                .isInstanceOf(OrderPublishingException.class)
                .hasMessage("Order " + ORDER_NUMBER + " could not be placed, please retry later")
                .hasRootCauseMessage("broker down");
    }

    @Test
    void sendOrder_shouldFailWhenAckDoesNotArriveInTime() {
        when(kafkaTemplate.send(TOPIC, ORDER_NUMBER, event)).thenReturn(new CompletableFuture<>());

        assertThatThrownBy(() -> producer.sendOrder(event))
                .isInstanceOf(OrderPublishingException.class)
                .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);
    }

    @Test
    void sendOrder_shouldWrapSynchronousSerializationFailure() {
        when(kafkaTemplate.send(TOPIC, ORDER_NUMBER, event)).thenThrow(new SerializationException("registry down"));

        assertThatThrownBy(() -> producer.sendOrder(event))
                .isInstanceOf(OrderPublishingException.class)
                .hasCauseInstanceOf(SerializationException.class);
    }

    @Test
    void sendOrder_shouldRestoreInterruptFlagWhenInterrupted() {
        when(kafkaTemplate.send(TOPIC, ORDER_NUMBER, event)).thenReturn(new CompletableFuture<>());
        Thread.currentThread().interrupt();

        try {
            assertThatThrownBy(() -> producer.sendOrder(event))
                    .isInstanceOf(OrderPublishingException.class)
                    .hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    private SendResult<String, OrderPlacedEvent> acked() {
        RecordMetadata metadata = new RecordMetadata(new TopicPartition(TOPIC, 2), 7L, 0, 0L, 0, 0);
        return new SendResult<>(new ProducerRecord<>(TOPIC, ORDER_NUMBER, event), metadata);
    }
}
