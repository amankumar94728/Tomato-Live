package com.tomato.live.order;

import com.tomato.live.common.Geo;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One row of the orders table. */
public record Order(
        UUID id, UUID customerId, UUID restaurantId, UUID riderId,
        OrderStatus status, PaymentStatus paymentStatus, BigDecimal total, List<Item> items,
        Geo.Point pickup, Geo.Point drop, String dropAddress, String requestHash, int version,
        Instant promisedAt, Instant placedAt, Instant paidAt, Instant acceptedAt, Instant readyAt,
        Instant assignedAt, Instant pickedUpAt, Instant deliveredAt, Instant cancelledAt) {

    public record Item(UUID menuItemId, String name, int qty, BigDecimal price) {}
}
