package market.cosmocats.api.messaging;

import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import market.cosmocats.api.application.exception.OrderEventRejectedException;
import market.cosmocats.api.application.service.OrderService;
import market.cosmocats.api.config.KafkaConsumerConfiguration;
import market.cosmocats.api.config.KafkaTopicConfiguration;
import market.cosmocats.api.messaging.avro.OrderLine;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Real OrderConsumer, listener container and error handler (retries + dead-letter topic)
 * against an embedded broker. OrderService is mocked, so the test is only about Kafka.
 */
@SpringBootTest(
        classes = {OrderConsumer.class, KafkaConsumerConfiguration.class, KafkaTopicConfiguration.class},
        properties = {
                "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
                "spring.kafka.properties.schema.registry.url=" + OrderConsumerEmbeddedKafkaTest.REGISTRY_URL,
                "spring.kafka.consumer.group-id=order-consumer-test",
                "cosmocats.kafka.retry.interval-ms=100"
        })
@ImportAutoConfiguration(KafkaAutoConfiguration.class)
@EmbeddedKafka(partitions = 3, topics = {"order-placed", "order-placed.DLT"})
class OrderConsumerEmbeddedKafkaTest {

    static final String REGISTRY_URL = "mock://order-consumer-test";
    private static final String TOPIC = "order-placed";
    private static final String DLT = TOPIC + ".DLT";
    private static final Duration WAIT = Duration.ofSeconds(15);

    @MockBean
    private OrderService orderService;

    @Autowired
    private EmbeddedKafkaBroker broker;

    private Producer<String, Object> avroProducer;
    private Producer<String, byte[]> rawProducer;
    private Consumer<String, byte[]> dltConsumer;

    @BeforeEach
    void setUp() {
        Map<String, Object> producerProps = KafkaTestUtils.producerProps(broker);
        producerProps.put("key.serializer", StringSerializer.class);
        producerProps.put("value.serializer", KafkaAvroSerializer.class);
        producerProps.put("schema.registry.url", REGISTRY_URL);
        avroProducer = new KafkaProducer<>(producerProps);

        Map<String, Object> rawProps = KafkaTestUtils.producerProps(broker);
        rawProps.put("key.serializer", StringSerializer.class);
        rawProps.put("value.serializer", ByteArraySerializer.class);
        rawProducer = new KafkaProducer<>(rawProps);

        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps("dlt-reader-" + UUID.randomUUID(), "false", broker);
        consumerProps.put("key.deserializer", StringDeserializer.class);
        consumerProps.put("value.deserializer", ByteArrayDeserializer.class);
        dltConsumer = new KafkaConsumer<>(consumerProps);
        broker.consumeFromAnEmbeddedTopic(dltConsumer, true, DLT);
        dltConsumer.assignment().forEach(dltConsumer::position); // seekToEnd is lazy: pin the position now
    }

    @AfterEach
    void tearDown() {
        avroProducer.close();
        rawProducer.close();
        dltConsumer.close();
        reset(orderService);
    }

    @Test
    void consumeOrder_shouldPassTheDeserializedEventToTheService() throws Exception {
        OrderPlacedEvent event = event();
        when(orderService.saveOrder(event)).thenReturn(true);

        avroProducer.send(new ProducerRecord<>(TOPIC, event.getOrderNumber(), event)).get();

        verify(orderService, timeout(WAIT.toMillis())).saveOrder(event);
        verify(orderService, after(1000).times(1)).saveOrder(any());
    }

    @Test
    void rejectedEvent_shouldGoStraightToDeadLetterTopicWithoutRetries() throws Exception {
        OrderPlacedEvent event = event();
        when(orderService.saveOrder(event)).thenThrow(new OrderEventRejectedException("unknown products: [99]"));

        avroProducer.send(new ProducerRecord<>(TOPIC, event.getOrderNumber(), event)).get();

        ConsumerRecord<String, byte[]> dead = KafkaTestUtils.getSingleRecord(dltConsumer, DLT, WAIT);
        assertThat(dead.key()).isEqualTo(event.getOrderNumber());
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN)).isEqualTo(OrderEventRejectedException.class.getName());
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("unknown products: [99]");
        assertThat(header(dead, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(TOPIC);
        assertThat(decodeAvro(dead)).isEqualTo(event);
        verify(orderService, times(1)).saveOrder(any());
    }

    @Test
    void transientFailure_shouldBeRetriedTwiceThenDeadLettered() throws Exception {
        OrderPlacedEvent event = event();
        when(orderService.saveOrder(event)).thenThrow(new IllegalStateException("database is down"));

        avroProducer.send(new ProducerRecord<>(TOPIC, event.getOrderNumber(), event)).get();

        ConsumerRecord<String, byte[]> dead = KafkaTestUtils.getSingleRecord(dltConsumer, DLT, WAIT);
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN)).isEqualTo(IllegalStateException.class.getName());
        verify(orderService, times(3)).saveOrder(event);
    }

    @Test
    void transientFailure_shouldSucceedOnRetryWithoutDeadLettering() throws Exception {
        OrderPlacedEvent event = event();
        when(orderService.saveOrder(event))
                .thenThrow(new IllegalStateException("database blip"))
                .thenReturn(true);

        avroProducer.send(new ProducerRecord<>(TOPIC, event.getOrderNumber(), event)).get();

        verify(orderService, timeout(WAIT.toMillis()).times(2)).saveOrder(event);
        assertThat(KafkaTestUtils.getRecords(dltConsumer, Duration.ofSeconds(2))).isEmpty();
    }

    @Test
    void poisonPill_shouldGoToDeadLetterTopicAsRawBytesWithoutCallingTheService() throws Exception {
        byte[] garbage = "definitely not avro".getBytes(StandardCharsets.UTF_8);

        rawProducer.send(new ProducerRecord<>(TOPIC, "bad-key", garbage)).get();

        ConsumerRecord<String, byte[]> dead = KafkaTestUtils.getSingleRecord(dltConsumer, DLT, WAIT);
        assertThat(dead.key()).isEqualTo("bad-key");
        assertThat(dead.value()).isEqualTo(garbage);
        assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_FQCN))
                .isEqualTo("org.springframework.kafka.support.serializer.DeserializationException");
        verify(orderService, never()).saveOrder(any());
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        assertThat(header).as("header %s", name).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private static Object decodeAvro(ConsumerRecord<String, byte[]> record) {
        try (KafkaAvroDeserializer deserializer = new KafkaAvroDeserializer()) {
            deserializer.configure(Map.of("schema.registry.url", REGISTRY_URL, "specific.avro.reader", true), false);
            return deserializer.deserialize(record.topic(), record.value());
        }
    }

    private static OrderPlacedEvent event() {
        return OrderPlacedEvent.newBuilder()
                .setOrderNumber(UUID.randomUUID().toString())
                .setCustomerCatName("Barsik")
                .setPlacedAt(Instant.parse("2026-12-03T12:00:00.123456Z"))
                .setItems(List.of(OrderLine.newBuilder()
                        .setProductId(1L)
                        .setProductName("Star Milk")
                        .setQuantity(2)
                        .setUnitPrice(new BigDecimal("45.50"))
                        .build()))
                .setTotalAmount(new BigDecimal("91.00"))
                .build();
    }
}
