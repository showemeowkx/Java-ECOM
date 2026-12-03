package market.cosmocats.api.messaging;

import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import market.cosmocats.api.config.KafkaTopicConfiguration;
import market.cosmocats.api.messaging.avro.OrderLine;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real OrderProducer + KafkaTemplate against an embedded broker; a plain test consumer
 * reads what landed in the topic. No database or Docker involved.
 */
@SpringBootTest(
        classes = {OrderProducer.class, KafkaTopicConfiguration.class},
        properties = {
                "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
                "spring.kafka.properties.schema.registry.url=" + OrderProducerEmbeddedKafkaTest.REGISTRY_URL
        })
@ImportAutoConfiguration(KafkaAutoConfiguration.class)
@EmbeddedKafka(partitions = 3, topics = {"order-placed", "order-placed.DLT"})
class OrderProducerEmbeddedKafkaTest {

    static final String REGISTRY_SCOPE = "order-producer-test";
    static final String REGISTRY_URL = "mock://" + REGISTRY_SCOPE;
    private static final String TOPIC = "order-placed";

    @Autowired
    private OrderProducer orderProducer;

    @Autowired
    private EmbeddedKafkaBroker broker;

    private Consumer<String, Object> testConsumer;

    @BeforeEach
    void subscribeTestConsumer() {
        Map<String, Object> props = KafkaTestUtils.consumerProps("producer-test-" + UUID.randomUUID(), "false", broker);
        props.put("key.deserializer", StringDeserializer.class);
        props.put("value.deserializer", KafkaAvroDeserializer.class);
        props.put("schema.registry.url", REGISTRY_URL);
        props.put("specific.avro.reader", true);
        testConsumer = new KafkaConsumer<>(props);
        broker.consumeFromAnEmbeddedTopic(testConsumer, true, TOPIC);
        testConsumer.assignment().forEach(testConsumer::position); // seekToEnd is lazy: pin the position now
    }

    @AfterEach
    void closeTestConsumer() {
        testConsumer.close();
    }

    @Test
    void sendOrder_shouldPublishAvroEventKeyedByOrderNumber() throws Exception {
        OrderPlacedEvent event = event("Barsik");

        orderProducer.sendOrder(event);

        ConsumerRecord<String, Object> record = KafkaTestUtils.getSingleRecord(testConsumer, TOPIC, Duration.ofSeconds(10));
        assertThat(record.key()).isEqualTo(event.getOrderNumber());
        assertThat(record.value()).isInstanceOf(OrderPlacedEvent.class).isEqualTo(event);

        OrderPlacedEvent received = (OrderPlacedEvent) record.value();
        assertThat(received.getCustomerCatName()).isEqualTo("Barsik");
        assertThat(received.getItems()).extracting(OrderLine::getProductName).containsExactly("Star Milk", "Comet Yarn");
        assertThat(received.getTotalAmount()).isEqualByComparingTo("190.99");

        assertThat(MockSchemaRegistry.getClientForScope(REGISTRY_SCOPE).getAllSubjects())
                .contains(TOPIC + "-value");
    }

    @Test
    void sendOrder_shouldKeepEventsOfOneOrderOnOnePartitionAndInOrder() {
        OrderPlacedEvent first = event("Barsik");
        OrderPlacedEvent second = OrderPlacedEvent.newBuilder(first).setCustomerCatName("Barsik again").build();

        orderProducer.sendOrder(first);
        orderProducer.sendOrder(second);

        List<ConsumerRecord<String, Object>> records = new ArrayList<>();
        ConsumerRecords<String, Object> polled = KafkaTestUtils.getRecords(testConsumer, Duration.ofSeconds(10), 2);
        polled.forEach(records::add);

        assertThat(records).hasSize(2);
        assertThat(records).extracting(ConsumerRecord::partition).containsOnly(records.get(0).partition());
        assertThat(records).extracting(r -> ((OrderPlacedEvent) r.value()).getCustomerCatName())
                .containsExactly("Barsik", "Barsik again");
        assertThat(records.get(1).offset()).isGreaterThan(records.get(0).offset());
    }

    private static OrderPlacedEvent event(String cat) {
        return OrderPlacedEvent.newBuilder()
                .setOrderNumber(UUID.randomUUID().toString())
                .setCustomerCatName(cat)
                .setPlacedAt(Instant.parse("2026-12-03T12:00:00.123456Z"))
                .setItems(List.of(
                        line(1L, "Star Milk", 2, "45.50"),
                        line(2L, "Comet Yarn", 1, "99.99")))
                .setTotalAmount(new BigDecimal("190.99"))
                .build();
    }

    private static OrderLine line(long id, String name, int quantity, String price) {
        return OrderLine.newBuilder()
                .setProductId(id)
                .setProductName(name)
                .setQuantity(quantity)
                .setUnitPrice(new BigDecimal(price))
                .build();
    }
}
