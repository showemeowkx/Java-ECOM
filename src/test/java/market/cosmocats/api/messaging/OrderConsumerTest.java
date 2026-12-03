package market.cosmocats.api.messaging;

import market.cosmocats.api.application.exception.OrderEventRejectedException;
import market.cosmocats.api.application.service.OrderService;
import market.cosmocats.api.messaging.avro.OrderPlacedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderConsumerTest {

    @Mock
    private OrderService orderService;

    @InjectMocks
    private OrderConsumer orderConsumer;

    private final OrderPlacedEvent event = OrderPlacedEvent.newBuilder()
            .setOrderNumber("0a662d45-d0c3-46bd-8eba-18eca4e07cf9")
            .setCustomerCatName("Barsik")
            .setPlacedAt(Instant.parse("2026-12-03T12:00:00Z"))
            .setItems(List.of())
            .setTotalAmount(new BigDecimal("0.00"))
            .build();

    @Test
    void consumeOrder_shouldSaveOrder() {
        when(orderService.saveOrder(event)).thenReturn(true);

        orderConsumer.consumeOrder(event, 2, 7L);

        verify(orderService).saveOrder(event);
    }

    @Test
    void consumeOrder_shouldAcceptRedeliveredEventWithoutFailing() {
        when(orderService.saveOrder(event)).thenReturn(false);

        assertThatCode(() -> orderConsumer.consumeOrder(event, 2, 8L)).doesNotThrowAnyException();
        verify(orderService).saveOrder(event);
    }

    @Test
    void consumeOrder_shouldLetRejectionReachTheContainerErrorHandler() {
        when(orderService.saveOrder(event)).thenThrow(new OrderEventRejectedException("unknown products"));

        assertThatThrownBy(() -> orderConsumer.consumeOrder(event, 2, 9L))
                .isInstanceOf(OrderEventRejectedException.class);
    }
}
