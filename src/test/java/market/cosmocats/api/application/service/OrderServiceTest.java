package market.cosmocats.api.application.service;

import market.cosmocats.api.application.dto.OrderItemReq;
import market.cosmocats.api.application.dto.OrderPlacedResp;
import market.cosmocats.api.application.dto.OrderReq;
import market.cosmocats.api.application.dto.OrderResp;
import market.cosmocats.api.application.exception.ConflictException;
import market.cosmocats.api.application.exception.OrderEventRejectedException;
import market.cosmocats.api.application.exception.OrderPublishingException;
import market.cosmocats.api.application.exception.ResourceNotFoundException;
import market.cosmocats.api.application.mapper.OrderEventMapper;
import market.cosmocats.api.application.mapper.OrderMapper;
import market.cosmocats.api.application.repository.OrderRepository;
import market.cosmocats.api.application.repository.ProductRepository;
import market.cosmocats.api.domain.Category;
import market.cosmocats.api.domain.Order;
import market.cosmocats.api.domain.OrderItem;
import market.cosmocats.api.domain.OrderStatus;
import market.cosmocats.api.domain.Product;
import market.cosmocats.api.messaging.OrderProducer;
import market.cosmocats.api.messaging.avro.OrderLine;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    private static final UUID ORDER_NUMBER = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00.123456Z");

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ProductRepository productRepository;

    @Spy
    private OrderMapper orderMapper = new OrderMapper();

    @Spy
    private OrderEventMapper orderEventMapper = new OrderEventMapper();

    @Mock
    private OrderProducer orderProducer;

    @Spy
    private Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @InjectMocks
    private OrderService orderService;

    private Product milk;
    private Product toy;

    @BeforeEach
    void setUp() {
        Category category = new Category("Space Food");
        category.setId(10L);
        milk = buildProduct(1L, "Cosmic Milk", "45.50", category);
        toy = buildProduct(2L, "Star Toy", "10.00", category);
    }

    @Nested
    @DisplayName("placeOrder")
    class PlaceOrder {

        @Test
        void shouldPublishEventWithCurrentPricesAndReturnIt() {
            when(productRepository.findAllById(anyCollection())).thenReturn(List.of(milk, toy));

            OrderPlacedResp resp = orderService.placeOrder(req(item(1L, 2), item(2L, 3)));

            ArgumentCaptor<OrderPlacedEvent> captor = ArgumentCaptor.forClass(OrderPlacedEvent.class);
            verify(orderProducer).sendOrder(captor.capture());
            OrderPlacedEvent event = captor.getValue();
            assertThat(UUID.fromString(event.getOrderNumber())).isEqualTo(resp.orderNumber);
            assertThat(event.getCustomerCatName()).isEqualTo("Barsik");
            assertThat(event.getPlacedAt()).isEqualTo(NOW);
            assertThat(event.getItems())
                    .extracting(OrderLine::getProductId, OrderLine::getProductName, OrderLine::getQuantity)
                    .containsExactly(tuple(1L, "Cosmic Milk", 2), tuple(2L, "Star Toy", 3));
            assertThat(event.getItems().get(0).getUnitPrice()).isEqualByComparingTo("45.50");
            assertThat(event.getTotalAmount()).isEqualTo(new BigDecimal("121.00"));

            assertThat(resp.customerCatName).isEqualTo("Barsik");
            assertThat(resp.placedAt).isEqualTo(NOW);
            assertThat(resp.items).extracting(i -> i.productName).containsExactly("Cosmic Milk", "Star Toy");
            assertThat(resp.items.get(0).lineTotal).isEqualByComparingTo("91.00");
            assertThat(resp.totalAmount).isEqualByComparingTo("121.00");
            verifyNoInteractions(orderRepository);
        }

        @Test
        void shouldGenerateNewOrderNumberForEveryOrder() {
            when(productRepository.findAllById(anyCollection())).thenReturn(List.of(milk));

            UUID first = orderService.placeOrder(req(item(1L, 1))).orderNumber;
            UUID second = orderService.placeOrder(req(item(1L, 1))).orderNumber;

            assertThat(first).isNotEqualTo(second);
        }

        @Test
        void shouldThrowWithAllMissingIdsAndNotPublish() {
            when(productRepository.findAllById(anyCollection())).thenReturn(List.of(milk));

            assertThatThrownBy(() -> orderService.placeOrder(req(item(1L, 1), item(99L, 1), item(98L, 1))))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessage("Products not found: [98, 99]");
            verifyNoInteractions(orderProducer);
        }

        @Test
        void shouldPropagatePublishingFailure() {
            when(productRepository.findAllById(anyCollection())).thenReturn(List.of(milk));
            doThrow(new OrderPublishingException("down", null)).when(orderProducer).sendOrder(any());

            assertThatThrownBy(() -> orderService.placeOrder(req(item(1L, 1))))
                    .isInstanceOf(OrderPublishingException.class);
        }
    }

    @Nested
    @DisplayName("saveOrder (from order-placed event)")
    class SaveOrder {

        private final UUID number = UUID.fromString("0a662d45-d0c3-46bd-8eba-18eca4e07cf9");

        @Test
        void shouldStoreOrderWithEventTimeAndEventPrices() {
            when(orderRepository.findByNaturalId(number)).thenReturn(Optional.empty());
            when(productRepository.findAllById(anyCollection())).thenReturn(List.of(milk, toy));

            boolean saved = orderService.saveOrder(event(number.toString(), line(1L, 2, "40.00"), line(2L, 1, "10.00")));

            assertThat(saved).isTrue();
            ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
            verify(orderRepository).saveAndFlush(captor.capture());
            Order order = captor.getValue();
            assertThat(order.getOrderNumber()).isEqualTo(number);
            assertThat(order.getCustomerCatName()).isEqualTo("Barsik");
            assertThat(order.getCreatedAt()).isEqualTo(NOW);
            assertThat(order.getStatus()).isEqualTo(OrderStatus.NEW);
            assertThat(order.getItems())
                    .extracting(i -> i.getProduct().getId(), OrderItem::getQuantity, i -> i.getUnitPrice().toPlainString())
                    .containsExactly(tuple(1L, 2, "40.00"), tuple(2L, 1, "10.00"));
            assertThat(order.getItems()).allSatisfy(i -> assertThat(i.getOrder()).isSameAs(order));
            assertThat(order.getTotalAmount()).isEqualByComparingTo("90.00");
        }

        @Test
        void shouldSkipEventForAlreadySavedOrder() {
            when(orderRepository.findByNaturalId(number)).thenReturn(Optional.of(buildOrder(number, OrderStatus.PAID)));

            boolean saved = orderService.saveOrder(event(number.toString(), line(1L, 1, "45.50")));

            assertThat(saved).isFalse();
            verify(orderRepository, never()).saveAndFlush(any());
            verifyNoInteractions(productRepository);
        }

        @Test
        void shouldRejectEventWithUnknownProducts() {
            when(orderRepository.findByNaturalId(number)).thenReturn(Optional.empty());
            when(productRepository.findAllById(anyCollection())).thenReturn(List.of(milk));

            assertThatThrownBy(() -> orderService.saveOrder(event(number.toString(),
                    line(1L, 1, "45.50"), line(99L, 1, "1.00"), line(98L, 1, "1.00"))))
                    .isInstanceOf(OrderEventRejectedException.class)
                    .hasMessage("Order " + number + " references unknown products: [98, 99]");
            verify(orderRepository, never()).saveAndFlush(any());
        }

        @Test
        void shouldRejectEventWithoutItems() {
            when(orderRepository.findByNaturalId(number)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> orderService.saveOrder(event(number.toString())))
                    .isInstanceOf(OrderEventRejectedException.class)
                    .hasMessage("Order " + number + " has no items");
        }

        @Test
        void shouldRejectEventWithMalformedOrderNumber() {
            assertThatThrownBy(() -> orderService.saveOrder(event("not-a-uuid", line(1L, 1, "45.50"))))
                    .isInstanceOf(OrderEventRejectedException.class)
                    .hasMessage("Order number 'not-a-uuid' is not a UUID");
            verifyNoInteractions(orderRepository);
        }

        private OrderPlacedEvent event(String orderNumber, OrderLine... lines) {
            return OrderPlacedEvent.newBuilder()
                    .setOrderNumber(orderNumber)
                    .setCustomerCatName("Barsik")
                    .setPlacedAt(NOW)
                    .setItems(List.of(lines))
                    .setTotalAmount(new BigDecimal("0.00"))
                    .build();
        }

        private OrderLine line(long productId, int quantity, String unitPrice) {
            return OrderLine.newBuilder()
                    .setProductId(productId)
                    .setProductName("ignored")
                    .setQuantity(quantity)
                    .setUnitPrice(new BigDecimal(unitPrice))
                    .build();
        }
    }

    @Nested
    @DisplayName("getAllOrders / getOrder")
    class ReadOrders {

        @Test
        void shouldReturnAllOrdersNewestFirst() {
            Order older = buildOrder(UUID.randomUUID(), OrderStatus.PAID);
            Order newer = buildOrder(ORDER_NUMBER, OrderStatus.NEW);
            when(orderRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(newer, older));

            List<OrderResp> result = orderService.getAllOrders();

            assertThat(result).extracting(r -> r.orderNumber).containsExactly(ORDER_NUMBER, older.getOrderNumber());
        }

        @Test
        void shouldFindOrderByNaturalId() {
            when(orderRepository.findByNaturalId(ORDER_NUMBER)).thenReturn(Optional.of(buildOrder(ORDER_NUMBER, OrderStatus.NEW)));

            OrderResp resp = orderService.getOrder(ORDER_NUMBER);

            assertThat(resp.orderNumber).isEqualTo(ORDER_NUMBER);
            assertThat(resp.items).hasSize(1);
            assertThat(resp.totalAmount).isEqualByComparingTo("45.50");
        }

        @Test
        void shouldThrowWhenOrderNotFound() {
            when(orderRepository.findByNaturalId(ORDER_NUMBER)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> orderService.getOrder(ORDER_NUMBER))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessage("Order " + ORDER_NUMBER + " not found");
        }
    }

    @Nested
    @DisplayName("updateStatus")
    class UpdateStatus {

        @Test
        void shouldChangeStatusOfActiveOrder() {
            Order order = buildOrder(ORDER_NUMBER, OrderStatus.NEW);
            when(orderRepository.findByNaturalId(ORDER_NUMBER)).thenReturn(Optional.of(order));
            when(orderRepository.saveAndFlush(order)).thenReturn(order);

            OrderResp resp = orderService.updateStatus(ORDER_NUMBER, OrderStatus.PAID);

            assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
            assertThat(resp.status).isEqualTo(OrderStatus.PAID);
        }

        @ParameterizedTest
        @EnumSource(value = OrderStatus.class, names = {"DELIVERED", "CANCELLED"})
        void shouldRejectChangeOfFinishedOrder(OrderStatus finalStatus) {
            Order order = buildOrder(ORDER_NUMBER, finalStatus);
            when(orderRepository.findByNaturalId(ORDER_NUMBER)).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> orderService.updateStatus(ORDER_NUMBER, OrderStatus.PAID))
                    .isInstanceOf(ConflictException.class)
                    .hasMessageContaining("is already " + finalStatus);
            assertThat(order.getStatus()).isEqualTo(finalStatus);
            verify(orderRepository, never()).saveAndFlush(any());
        }
    }

    @Nested
    @DisplayName("deleteOrder")
    class DeleteOrder {

        @Test
        void shouldDeleteAndFlush() {
            Order order = buildOrder(ORDER_NUMBER, OrderStatus.NEW);
            when(orderRepository.findByNaturalId(ORDER_NUMBER)).thenReturn(Optional.of(order));

            orderService.deleteOrder(ORDER_NUMBER);

            verify(orderRepository).delete(order);
            verify(orderRepository).flush();
        }

        @Test
        void shouldThrowAndNotDeleteWhenMissing() {
            when(orderRepository.findByNaturalId(ORDER_NUMBER)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> orderService.deleteOrder(ORDER_NUMBER))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(orderRepository, never()).delete(any());
        }
    }

    private static OrderReq req(OrderItemReq... items) {
        OrderReq req = new OrderReq();
        req.customerCatName = "  Barsik  ";
        req.items = List.of(items);
        return req;
    }

    private static OrderItemReq item(Long productId, int quantity) {
        OrderItemReq item = new OrderItemReq();
        item.productId = productId;
        item.quantity = quantity;
        return item;
    }

    private static Product buildProduct(Long id, String name, String price, Category category) {
        Product p = new Product();
        p.setId(id);
        p.setName(name);
        p.setPrice(new BigDecimal(price));
        p.setCategory(category);
        return p;
    }

    private Order buildOrder(UUID orderNumber, OrderStatus status) {
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setCustomerCatName("Barsik");
        order.setStatus(status);
        order.setCreatedAt(Instant.now());
        OrderItem item = new OrderItem();
        item.setProduct(milk);
        item.setQuantity(1);
        item.setUnitPrice(milk.getPrice());
        order.addItem(item);
        return order;
    }
}
