package market.cosmocats.api.presentation;

import jakarta.validation.Valid;
import market.cosmocats.api.application.dto.OrderPlacedResp;
import market.cosmocats.api.application.dto.OrderReq;
import market.cosmocats.api.application.dto.OrderResp;
import market.cosmocats.api.application.dto.OrderStatusReq;
import market.cosmocats.api.application.service.OrderService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@CrossOrigin(origins = "*")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @GetMapping
    public ResponseEntity<List<OrderResp>> getOrders() {
        return ResponseEntity.ok(orderService.getAllOrders());
    }

    @PostMapping
    public ResponseEntity<OrderPlacedResp> placeOrder(@Valid @RequestBody OrderReq req) {
        OrderPlacedResp placed = orderService.placeOrder(req);
        URI location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{orderNumber}")
                .buildAndExpand(placed.orderNumber)
                .toUri();
        return ResponseEntity.accepted().location(location).body(placed);
    }

    @GetMapping("/{orderNumber}")
    public ResponseEntity<OrderResp> getOrder(@PathVariable UUID orderNumber) {
        return ResponseEntity.ok(orderService.getOrder(orderNumber));
    }

    @PatchMapping("/{orderNumber}/status")
    public ResponseEntity<OrderResp> updateStatus(@PathVariable UUID orderNumber,
                                                  @Valid @RequestBody OrderStatusReq req) {
        return ResponseEntity.ok(orderService.updateStatus(orderNumber, req.status));
    }

    @DeleteMapping("/{orderNumber}")
    public ResponseEntity<Void> deleteOrder(@PathVariable UUID orderNumber) {
        orderService.deleteOrder(orderNumber);
        return ResponseEntity.noContent().build();
    }
}
