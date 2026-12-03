package market.cosmocats.api.application.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

public class OrderReq {

    @NotBlank(message = "Customer cat name is required")
    @Size(max = 100, message = "Customer cat name must be at most 100 chars")
    public String customerCatName;

    @NotEmpty(message = "Order must contain at least one item")
    public List<@Valid OrderItemReq> items;
}
