package market.cosmocats.api.messaging;

import io.confluent.kafka.schemaregistry.avro.AvroSchema;
import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient;
import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import market.cosmocats.api.messaging.avro.OrderLine;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OrderPlacedEventSchemaTest {

    private static final String SCOPE = "order-placed-schema-test";
    private static final String TOPIC = "order-placed";
    private static final String SUBJECT = TOPIC + "-value";
    private static final Map<String, Object> CONFIG = Map.of(
            "schema.registry.url", "mock://" + SCOPE,
            "specific.avro.reader", true);

    @AfterEach
    void dropRegistry() {
        MockSchemaRegistry.dropScope(SCOPE);
    }

    @Test
    void shouldRoundTripThroughConfluentAvroSerdeAndRegisterSchema() throws Exception {
        OrderPlacedEvent event = OrderPlacedEvent.newBuilder()
                .setOrderNumber(UUID.randomUUID().toString())
                .setCustomerCatName("Barsik")
                .setPlacedAt(Instant.parse("2026-12-03T17:45:12.123456Z"))
                .setItems(List.of(
                        line(1L, "Star Milk", 2, "45.50"),
                        line(2L, "Comet Yarn", 1, "99.99")))
                .setTotalAmount(new BigDecimal("190.99"))
                .build();

        byte[] bytes;
        OrderPlacedEvent restored;
        try (KafkaAvroSerializer serializer = new KafkaAvroSerializer();
             KafkaAvroDeserializer deserializer = new KafkaAvroDeserializer()) {
            serializer.configure(CONFIG, false);
            deserializer.configure(CONFIG, false);
            bytes = serializer.serialize(TOPIC, event);
            restored = (OrderPlacedEvent) deserializer.deserialize(TOPIC, bytes);
        }

        assertThat(bytes[0]).as("Confluent wire format magic byte").isZero();
        assertThat(restored).isEqualTo(event);
        assertThat(restored.getPlacedAt()).isEqualTo(Instant.parse("2026-12-03T17:45:12.123456Z"));
        assertThat(restored.getItems().get(0).getUnitPrice()).isEqualByComparingTo("45.50");
        assertThat(restored.getTotalAmount()).isEqualByComparingTo("190.99");

        SchemaRegistryClient registry = MockSchemaRegistry.getClientForScope(SCOPE);
        assertThat(registry.getAllSubjects()).containsExactly(SUBJECT);
        assertThat(registry.getLatestSchemaMetadata(SUBJECT).getSchema())
                .contains("\"name\":\"OrderPlacedEvent\"");
    }

    @Test
    void registryShouldAcceptBackwardCompatibleChangesAndRejectBreakingOnes() throws Exception {
        SchemaRegistryClient registry = MockSchemaRegistry.getClientForScope(SCOPE);
        registry.register(SUBJECT, new AvroSchema(OrderPlacedEvent.getClassSchema()));

        String withOptionalField = OrderPlacedEvent.getClassSchema().toString()
                .replace("{\"name\":\"totalAmount\"",
                        "{\"name\":\"promoCode\",\"type\":[\"null\",\"string\"],\"default\":null},{\"name\":\"totalAmount\"");
        String withRequiredField = OrderPlacedEvent.getClassSchema().toString()
                .replace("{\"name\":\"totalAmount\"",
                        "{\"name\":\"planet\",\"type\":\"string\"},{\"name\":\"totalAmount\"");

        assertThat(registry.testCompatibility(SUBJECT, new AvroSchema(withOptionalField))).isTrue();
        assertThat(registry.testCompatibility(SUBJECT, new AvroSchema(withRequiredField))).isFalse();
    }

    private static OrderLine line(long productId, String name, int quantity, String unitPrice) {
        return OrderLine.newBuilder()
                .setProductId(productId)
                .setProductName(name)
                .setQuantity(quantity)
                .setUnitPrice(new BigDecimal(unitPrice))
                .build();
    }
}
