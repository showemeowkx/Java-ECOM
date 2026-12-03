package market.cosmocats.api.application.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class OrderPlacedResp {
    public UUID orderNumber;
    public String customerCatName;
    public Instant placedAt;
    public List<OrderItemResp> items;
    public BigDecimal totalAmount;
}
