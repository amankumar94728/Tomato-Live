package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;
import java.util.List;

public record CreateOrderRequest(
        @NotNull @JsonAlias("restaurantId") UUID restaurantId,
        @NotEmpty @Size(max = 50) List<@NotNull @Valid Item> items,
        @Schema(description = "Where to deliver. Defaults to the address saved on the customer's account.")
        @JsonAlias({"dropoff", "drop_location", "dropLocation", "delivery_location", "deliveryLocation",
                "delivery_address", "deliveryAddress", "customer_location", "customerLocation", "location", "address"})
        @Valid Drop drop) {

    @Schema(description = "Send menu_item_id, or the item's name. The menu price always wins over a price sent by the client.")
    public record Item(
            @JsonAlias({"menuItemId", "item_id", "itemId", "id"}) UUID menuItemId,
            @JsonAlias({"title", "item", "item_name"}) @Size(max = 120) String name,
            @JsonAlias("quantity") @NotNull @Min(1) @Max(50) Integer qty,
            @Schema(description = "Only used for off-menu items, which are accepted only while the eval test hooks are enabled")
            @JsonAlias({"unit_price", "unitPrice"}) @DecimalMin("0.01") @DecimalMax("100000") @Digits(integer = 6, fraction = 2) BigDecimal price) {}

    @JsonDeserialize(using = DropReader.class)
    public record Drop(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng,
            @Size(max = 300) String address) {}

    static class DropReader extends JsonDeserializer<Drop> {
        @Override
        public Drop deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonNode node = parser.readValueAsTree();
            if (!node.isObject()) return (Drop) context.handleUnexpectedToken(Drop.class, parser);
            return new Drop(number(node, "lat", "latitude"), number(node, "lng", "lon", "longitude"),
                    node.path("address").isTextual() ? node.get("address").asText() : null);
        }

        private static Double number(JsonNode node, String... names) {
            for (String name : names) if (node.path(name).isNumber()) return node.get(name).asDouble();
            return null; // reported by @NotNull
        }
    }
}
