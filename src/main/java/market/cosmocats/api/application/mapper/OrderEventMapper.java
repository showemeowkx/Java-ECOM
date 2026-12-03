package market.cosmocats.api.application.mapper;

import market.cosmocats.api.application.dto.OrderItemReq;
import market.cosmocats.api.application.dto.OrderItemResp;
import market.cosmocats.api.application.dto.OrderPlacedResp;
import market.cosmocats.api.domain.Order;
import market.cosmocats.api.domain.OrderItem;
import market.cosmocats.api.domain.OrderStatus;
import market.cosmocats.api.domain.Product;
import market.cosmocats.api.messaging.avro.OrderLine;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class OrderEventMapper {

    private static final int MONEY_SCALE = 2;

    public OrderPlacedEvent toEvent(UUID orderNumber, String customerCatName, Instant placedAt,
                                    List<OrderItemReq> items, Map<Long, Product> products) {
        List<OrderLine> lines = items.stream()
                .map(item -> toLine(item, products.get(item.productId)))
                .toList();
        BigDecimal total = lines.stream()
                .map(OrderEventMapper::lineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);

        return OrderPlacedEvent.newBuilder()
                .setOrderNumber(orderNumber.toString())
                .setCustomerCatName(customerCatName)
                .setPlacedAt(placedAt)
                .setItems(lines)
                .setTotalAmount(total)
                .build();
    }

    public OrderPlacedResp toResp(OrderPlacedEvent event) {
        OrderPlacedResp resp = new OrderPlacedResp();
        resp.orderNumber = UUID.fromString(event.getOrderNumber());
        resp.customerCatName = event.getCustomerCatName();
        resp.placedAt = event.getPlacedAt();
        resp.items = event.getItems().stream().map(OrderEventMapper::toItemResp).toList();
        resp.totalAmount = event.getTotalAmount();
        return resp;
    }

    /**
     * Rebuilds the order from the event: the event is the source of truth, so the order keeps
     * the cat's placement time and the prices the cat saw, not today's prices.
     */
    public Order toEntity(OrderPlacedEvent event, UUID orderNumber, Map<Long, Product> products) {
        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setCustomerCatName(event.getCustomerCatName());
        order.setCreatedAt(event.getPlacedAt());
        order.setStatus(OrderStatus.NEW);
        for (OrderLine line : event.getItems()) {
            OrderItem item = new OrderItem();
            item.setProduct(products.get(line.getProductId()));
            item.setQuantity(line.getQuantity());
            item.setUnitPrice(line.getUnitPrice());
            order.addItem(item);
        }
        return order;
    }

    private static OrderLine toLine(OrderItemReq item, Product product) {
        return OrderLine.newBuilder()
                .setProductId(product.getId())
                .setProductName(product.getName())
                .setQuantity(item.quantity)
                .setUnitPrice(product.getPrice().setScale(MONEY_SCALE, RoundingMode.UNNECESSARY))
                .build();
    }

    private static OrderItemResp toItemResp(OrderLine line) {
        OrderItemResp resp = new OrderItemResp();
        resp.productId = line.getProductId();
        resp.productName = line.getProductName();
        resp.quantity = line.getQuantity();
        resp.unitPrice = line.getUnitPrice();
        resp.lineTotal = lineTotal(line);
        return resp;
    }

    private static BigDecimal lineTotal(OrderLine line) {
        return line.getUnitPrice().multiply(BigDecimal.valueOf(line.getQuantity()));
    }
}
