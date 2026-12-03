package market.cosmocats.api.presentation;

import com.jayway.jsonpath.JsonPath;
import market.cosmocats.api.TestcontainersConfiguration;
import market.cosmocats.api.application.repository.OrderRepository;
import market.cosmocats.api.application.repository.ProductRepository;
import market.cosmocats.api.domain.Order;
import market.cosmocats.api.domain.OrderItem;
import market.cosmocats.api.domain.Product;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.liquibase.contexts=test",
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.kafka.properties.schema.registry.url=mock://cosmo-cats-api-it"
})
@EmbeddedKafka
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
abstract class AbstractApiIT {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ProductRepository productRepository;

    @BeforeEach
    void cleanDatabase() {
        jdbc.execute("TRUNCATE order_item, orders, product, category");
    }

    protected ResultActions postJson(String url, String body) throws Exception {
        return mockMvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    protected long createCategory(String title) throws Exception {
        return idOf(postJson("/api/categories", "{\"title\":\"" + title + "\"}"), "$.id");
    }

    protected long createProduct(String name, String price, long categoryId) throws Exception {
        return idOf(postJson("/api/products",
                "{\"name\":\"" + name + "\",\"price\":" + price + ",\"categoryId\":" + categoryId + "}"), "$.id");
    }

    /**
     * Stores an order straight in the database, bypassing Kafka, for tests that only need
     * an existing order (reads, status changes, reports). itemsJson: [{"productId":1,"quantity":2}].
     */
    protected String saveOrder(String itemsJson) {
        List<Map<String, Object>> items = JsonPath.read(itemsJson, "$");
        return transactionTemplate.execute(status -> {
            Order order = new Order();
            order.setCustomerCatName("Barsik");
            for (Map<String, Object> line : items) {
                Product product = productRepository.findById(((Number) line.get("productId")).longValue()).orElseThrow();
                OrderItem item = new OrderItem();
                item.setProduct(product);
                item.setQuantity(((Number) line.get("quantity")).intValue());
                item.setUnitPrice(product.getPrice());
                order.addItem(item);
            }
            return orderRepository.save(order).getOrderNumber().toString();
        });
    }

    protected void setStatus(String orderNumber, String status) throws Exception {
        mockMvc.perform(patch("/api/orders/" + orderNumber + "/status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"" + status + "\"}"))
                .andExpect(status().isOk());
    }

    protected int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }

    private static long idOf(ResultActions result, String path) throws Exception {
        String body = result.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, path)).longValue();
    }
}
